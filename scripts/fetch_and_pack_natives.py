#!/usr/bin/env python3
"""
Fetch Termux aarch64 mkvtoolnix + recursive dependencies, extract into a temp
sysroot, crawl ELF64 DT_NEEDED, rename binaries and versioned .so.X libraries
to flat lib*.so names, patch ELF64 DT_NEEDED/DT_SONAME/VERNEED/RPATH/RUNPATH
in-place using pure Python stdlib (no patchelf), and verify zero dangling deps.
"""

from __future__ import annotations

import gzip
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from collections import deque
from pathlib import Path
from typing import Dict, List, Optional, Set, Tuple

REPOS = [
    {
        "name": "termux-main",
        "bases": [
            "https://packages-cf.termux.dev/apt/termux-main",
            "https://packages.termux.dev/apt/termux-main",
        ],
        "dist": "stable",
        "comp": "main",
        "arch": "aarch64",
    },
    {
        "name": "termux-x11",
        "bases": [
            "https://packages-cf.termux.dev/apt/termux-x11",
            "https://packages.termux.dev/apt/termux-x11",
        ],
        "dist": "x11",
        "comp": "main",
        "arch": "aarch64",
    },
]

ANDROID_SYSTEM_LIBS: Set[str] = {
    "libc.so",
    "libm.so",
    "libdl.so",
    "liblog.so",
    "libandroid.so",
    "libmediandk.so",
    "libGLESv2.so",
    "libGLESv3.so",
    "libEGL.so",
    "libjnigraphics.so",
    "libaaudio.so",
    "libcamera2ndk.so",
    "libvulkan.so",
}

SKIP_META_PACKAGES: Set[str] = {
    "apt",
    "bash",
    "busybox",
    "ca-certificates",
    "command-not-found",
    "coreutils",
    "dash",
    "debianutils",
    "dialog",
    "dos2unix",
    "dpkg",
    "ed",
    "findutils",
    "gawk",
    "grep",
    "less",
    "nano",
    "ncurses-utils",
    "net-tools",
    "patch",
    "procps",
    "psmisc",
    "resolv-conf",
    "sed",
    "tar",
    "termux-am",
    "termux-am-socket",
    "termux-exec",
    "termux-keyring",
    "termux-licenses",
    "termux-tools",
    "util-linux",
}

TARGET_BINARIES = {
    "mkvmerge": "libmkvmerge.so",
    "mkvextract": "libmkvextract.so",
    "mkvpropedit": "libmkvpropedit.so",
}

TERMUX_USR_PREFIX = "/data/data/com.termux/files/usr"
OUT_DIR = Path("app/src/main/jniLibs/arm64-v8a")

# ELF64 constants
ELFMAG = b"\x7fELF"
ELFCLASS64 = 2
ELFDATA2LSB = 1
EM_AARCH64 = 183

SHT_DYNAMIC = 6
SHT_DYNSYM = 11
SHT_GNU_VERDEF = 0x6FFFFFFD
SHT_GNU_VERNEED = 0x6FFFFFFE

DT_NULL = 0
DT_NEEDED = 1
DT_SONAME = 14
DT_RPATH = 15
DT_RUNPATH = 29


def fetch_bytes(url: str, retries: int = 4, timeout: int = 60) -> bytes:
    last_err: Optional[Exception] = None
    for attempt in range(1, retries + 1):
        try:
            req = urllib.request.Request(
                url, headers={"User-Agent": "MKVRemux-NativePacker/1.0"}
            )
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.read()
        except Exception as exc:  # noqa: BLE001
            last_err = exc
            if attempt < retries:
                time.sleep(min(2**attempt, 10))
    raise RuntimeError(f"Failed to fetch {url}: {last_err}")


def fetch_repo_index(repo: dict) -> Tuple[str, str]:
    """Return (packages_text, working_base_url)."""
    errors: List[str] = []
    for base in repo["bases"]:
        for suffix in ("Packages.gz", "Packages"):
            url = (
                f"{base}/dists/{repo['dist']}/{repo['comp']}"
                f"/binary-{repo['arch']}/{suffix}"
            )
            try:
                raw = fetch_bytes(url, retries=3, timeout=60)
                text = (
                    gzip.decompress(raw).decode("utf-8", errors="replace")
                    if suffix.endswith(".gz")
                    else raw.decode("utf-8", errors="replace")
                )
                print(f"[repo] Loaded {repo['name']} index from {url} ({len(raw)} bytes)")
                return text, base
            except Exception as exc:  # noqa: BLE001
                errors.append(f"{url}: {exc}")
    raise RuntimeError(f"Could not load repo {repo['name']}:\n" + "\n".join(errors))


def parse_packages(text: str, base_url: str, repo_name: str) -> Tuple[Dict[str, dict], Dict[str, List[str]]]:
    pkgs: Dict[str, dict] = {}
    provides: Dict[str, List[str]] = {}
    for stanza in re.split(r"\n\s*\n", text.strip()):
        if not stanza.strip():
            continue
        entry: Dict[str, str] = {}
        current_key: Optional[str] = None
        for line in stanza.splitlines():
            if line.startswith((" ", "\t")) and current_key:
                entry[current_key] += " " + line.strip()
            elif ":" in line:
                key, val = line.split(":", 1)
                current_key = key.strip()
                entry[current_key] = val.strip()
        name = entry.get("Package")
        if not name or "Filename" not in entry:
            continue
        entry["_base_url"] = base_url
        entry["_repo"] = repo_name
        pkgs[name] = entry
        raw_prov = entry.get("Provides", "")
        for item in raw_prov.split(","):
            cand = clean_dep_token(item)
            if cand:
                provides.setdefault(cand, []).append(name)
    return pkgs, provides


def clean_dep_token(token: str) -> str:
    token = token.strip()
    if not token:
        return ""
    token = re.sub(r"\s*\([^)]*\)", "", token)
    token = token.split(":", 1)[0].strip()
    return token


def resolve_dependencies(
    roots: List[str],
    pkgs: Dict[str, dict],
    provides: Dict[str, List[str]],
) -> List[str]:
    selected: List[str] = []
    seen: Set[str] = set()
    skipped_meta: List[str] = []
    queue: deque[str] = deque(roots)

    while queue:
        pkg_name = queue.popleft()
        if pkg_name in seen:
            continue
        if pkg_name in SKIP_META_PACKAGES:
            skipped_meta.append(pkg_name)
            seen.add(pkg_name)
            continue
        if pkg_name not in pkgs:
            if pkg_name in provides and provides[pkg_name]:
                provider = provides[pkg_name][0]
                if provider not in seen:
                    queue.append(provider)
                seen.add(pkg_name)
                continue
            print(f"[deps] WARNING: unresolved package '{pkg_name}' (skipping)")
            seen.add(pkg_name)
            continue

        seen.add(pkg_name)
        selected.append(pkg_name)
        meta = pkgs[pkg_name]
        for field in ("Pre-Depends", "Depends"):
            raw = meta.get(field, "")
            if not raw:
                continue
            for group in raw.split(","):
                alts = [clean_dep_token(a) for a in group.split("|")]
                alts = [a for a in alts if a]
                if not alts:
                    continue
                chosen: Optional[str] = None
                for alt in alts:
                    if alt in SKIP_META_PACKAGES:
                        skipped_meta.append(alt)
                        chosen = None
                        break
                    if alt in pkgs:
                        chosen = alt
                        break
                    if alt in provides and provides[alt]:
                        chosen = provides[alt][0]
                        break
                if chosen and chosen not in seen:
                    queue.append(chosen)

    if skipped_meta:
        print(f"[deps] Skipped meta/non-ELF packages: {', '.join(sorted(set(skipped_meta)))}")
    return selected


def download_and_verify(meta: dict, dest: Path) -> None:
    url = f"{meta['_base_url'].rstrip('/')}/{meta['Filename'].lstrip('/')}"
    expected_sha = meta.get("SHA256", "").strip().lower()
    data = fetch_bytes(url, retries=4, timeout=120)
    if expected_sha:
        actual_sha = hashlib.sha256(data).hexdigest().lower()
        if actual_sha != expected_sha:
            raise RuntimeError(
                f"SHA256 mismatch for {meta['Package']}: expected {expected_sha}, got {actual_sha}"
            )
    dest.write_bytes(data)


def extract_deb(deb_path: Path, sysroot: Path) -> None:
    res = subprocess.run(
        ["dpkg-deb", "-x", str(deb_path), str(sysroot)],
        capture_output=True,
        text=True,
    )
    if res.returncode != 0:
        raise RuntimeError(
            f"dpkg-deb -x failed for {deb_path.name}:\n{res.stdout}\n{res.stderr}"
        )


def locate_usr_dir(sysroot: Path) -> Path:
    termux_usr = sysroot / "data" / "data" / "com.termux" / "files" / "usr"
    if termux_usr.is_dir():
        return termux_usr
    plain_usr = sysroot / "usr"
    if plain_usr.is_dir():
        return plain_usr
    raise RuntimeError(f"Could not locate usr directory inside {sysroot}")


def rewrite_termux_symlinks(sysroot: Path, usr_dir: Path) -> int:
    rewritten = 0
    for root, dirs, files in os.walk(sysroot, followlinks=False):
        for name in list(dirs) + list(files):
            full = Path(root) / name
            if not full.is_symlink():
                continue
            target = os.readlink(full)
            if target.startswith(TERMUX_USR_PREFIX):
                rel = target[len(TERMUX_USR_PREFIX) :].lstrip("/")
                new_target = str(usr_dir / rel)
                full.unlink()
                os.symlink(new_target, full)
                rewritten += 1
    return rewritten


def read_cstr(buf: bytes, offset: int) -> bytes:
    if offset < 0 or offset >= len(buf):
        raise ValueError(f"String table offset {offset} out of range (len={len(buf)})")
    end = buf.find(b"\x00", offset)
    if end == -1:
        raise ValueError(f"Unterminated C string at offset {offset}")
    return buf[offset:end]


class Elf64Info:
    def __init__(self, path: Path) -> None:
        self.path = path
        self.data = bytearray(path.read_bytes())
        self._parse_header()
        self.sections: List[dict] = self._parse_sections()

    def _parse_header(self) -> None:
        d = self.data
        if len(d) < 64 or d[:4] != ELFMAG:
            raise ValueError(f"{self.path}: not an ELF file")
        if d[4] != ELFCLASS64:
            raise ValueError(f"{self.path}: not ELF64")
        if d[5] != ELFDATA2LSB:
            raise ValueError(f"{self.path}: not little-endian")
        e_machine = struct.unpack_from("<H", d, 18)[0]
        if e_machine != EM_AARCH64:
            raise ValueError(f"{self.path}: unexpected e_machine={e_machine} (expected 183)")
        self.e_shoff = struct.unpack_from("<Q", d, 40)[0]
        self.e_shentsize = struct.unpack_from("<H", d, 58)[0]
        self.e_shnum = struct.unpack_from("<H", d, 60)[0]

    def _parse_sections(self) -> List[dict]:
        secs: List[dict] = []
        for i in range(self.e_shnum):
            off = self.e_shoff + i * self.e_shentsize
            sh_name, sh_type, sh_flags, sh_addr, sh_offset, sh_size, sh_link, sh_info, sh_addralign, sh_entsize = struct.unpack_from(
                "<IIQQQQIIQQ", self.data, off
            )
            secs.append(
                {
                    "type": sh_type,
                    "offset": sh_offset,
                    "size": sh_size,
                    "link": sh_link,
                    "entsize": sh_entsize,
                }
            )
        return secs

    def get_dyn_info(self) -> Tuple[List[str], Optional[str], List[str]]:
        needed: List[str] = []
        soname: Optional[str] = None
        rpaths: List[str] = []
        for sec in self.sections:
            if sec["type"] != SHT_DYNAMIC:
                continue
            str_sec = self.sections[sec["link"]]
            strtab = bytes(self.data[str_sec["offset"] : str_sec["offset"] + str_sec["size"]])
            entsize = sec["entsize"] or 16
            count = sec["size"] // entsize
            for i in range(count):
                off = sec["offset"] + i * entsize
                d_tag, d_val = struct.unpack_from("<qQ", self.data, off)
                if d_tag == DT_NULL:
                    break
                if d_tag == DT_NEEDED:
                    needed.append(read_cstr(strtab, d_val).decode("utf-8", errors="replace"))
                elif d_tag == DT_SONAME:
                    soname = read_cstr(strtab, d_val).decode("utf-8", errors="replace")
                elif d_tag in (DT_RPATH, DT_RUNPATH):
                    rpaths.append(read_cstr(strtab, d_val).decode("utf-8", errors="replace"))
        return needed, soname, rpaths

    def patch_in_place(self, rename_map: Dict[str, str]) -> List[str]:
        """Patch DT_NEEDED, DT_SONAME, SHT_GNU_VERNEED.vn_file, and Termux RPATH/RUNPATH."""
        changes: List[str] = []
        protected: Dict[int, List[Tuple[int, int, str]]] = {}
        planned: Dict[Tuple[int, int], Tuple[bytes, str]] = {}

        def add_protected(str_sec_off: int, str_sec_size: int, rel_off: int, label: str) -> None:
            if rel_off == 0:
                return
            strtab = bytes(self.data[str_sec_off : str_sec_off + str_sec_size])
            raw = read_cstr(strtab, rel_off)
            start = str_sec_off + rel_off
            end = start + len(raw) + 1
            protected.setdefault(str_sec_off, []).append((start, end, label))

        def plan_rewrite(str_sec_off: int, str_sec_size: int, rel_off: int, new_str: str, label: str) -> None:
            strtab = bytes(self.data[str_sec_off : str_sec_off + str_sec_size])
            old_bytes = read_cstr(strtab, rel_off)
            new_bytes = new_str.encode("utf-8")
            if len(new_bytes) > len(old_bytes):
                raise RuntimeError(
                    f"{self.path.name}: replacement '{new_str}' ({len(new_bytes)}B) longer than "
                    f"'{old_bytes.decode('utf-8', 'replace')}' ({len(old_bytes)}B) for {label}"
                )
            padded = new_bytes.ljust(len(old_bytes), b"\x00")
            abs_start = str_sec_off + rel_off
            abs_end = abs_start + len(old_bytes)
            key = (abs_start, abs_end)
            if key in planned:
                if planned[key][0] != padded:
                    raise RuntimeError(
                        f"{self.path.name}: conflicting rewrites at {key} for {label}"
                    )
                return
            planned[key] = (padded, f"{label}: {old_bytes.decode('utf-8', 'replace')} -> {new_str}")

        for sec in self.sections:
            if sec["type"] == SHT_DYNSYM:
                str_sec = self.sections[sec["link"]]
                entsize = sec["entsize"] or 24
                count = sec["size"] // entsize
                for i in range(count):
                    st_name = struct.unpack_from("<I", self.data, sec["offset"] + i * entsize)[0]
                    if st_name != 0:
                        add_protected(str_sec["offset"], str_sec["size"], st_name, f".dynsym[{i}]")

        for sec in self.sections:
            if sec["type"] == SHT_GNU_VERNEED:
                str_sec = self.sections[sec["link"]]
                pos = sec["offset"]
                limit = sec["offset"] + sec["size"]
                while pos + 16 <= limit:
                    vn_version, vn_cnt, vn_file, vn_aux, vn_next = struct.unpack_from("<HHIII", self.data, pos)
                    if vn_file != 0:
                        strtab = bytes(self.data[str_sec["offset"] : str_sec["offset"] + str_sec["size"]])
                        cur = read_cstr(strtab, vn_file).decode("utf-8", errors="replace")
                        if cur in rename_map:
                            plan_rewrite(
                                str_sec["offset"],
                                str_sec["size"],
                                vn_file,
                                rename_map[cur],
                                "VERNEED.vn_file",
                            )
                    aux_pos = pos + vn_aux
                    for _ in range(vn_cnt):
                        if aux_pos + 16 > limit:
                            break
                        vna_hash, vna_flags, vna_other, vna_name, vna_next = struct.unpack_from(
                            "<IHHII", self.data, aux_pos
                        )
                        if vna_name != 0:
                            add_protected(
                                str_sec["offset"],
                                str_sec["size"],
                                vna_name,
                                "VERNEED.vna_name",
                            )
                        if vna_next == 0:
                            break
                        aux_pos += vna_next
                    if vn_next == 0:
                        break
                    pos += vn_next
            elif sec["type"] == SHT_GNU_VERDEF:
                str_sec = self.sections[sec["link"]]
                pos = sec["offset"]
                limit = sec["offset"] + sec["size"]
                while pos + 20 <= limit:
                    vd_version, vd_flags, vd_ndx, vd_cnt, vd_hash, vd_aux, vd_next = struct.unpack_from(
                        "<HHHHIII", self.data, pos
                    )
                    aux_pos = pos + vd_aux
                    for _ in range(vd_cnt):
                        if aux_pos + 8 > limit:
                            break
                        vda_name, vda_next = struct.unpack_from("<II", self.data, aux_pos)
                        if vda_name != 0 and (vd_flags & 0x1) == 0:
                            add_protected(
                                str_sec["offset"],
                                str_sec["size"],
                                vda_name,
                                "VERDEF.vda_name",
                            )
                        if vda_next == 0:
                            break
                        aux_pos += vda_next
                    if vd_next == 0:
                        break
                    pos += vd_next

        for sec in self.sections:
            if sec["type"] != SHT_DYNAMIC:
                continue
            str_sec = self.sections[sec["link"]]
            strtab = bytes(self.data[str_sec["offset"] : str_sec["offset"] + str_sec["size"]])
            entsize = sec["entsize"] or 16
            count = sec["size"] // entsize
            for i in range(count):
                off = sec["offset"] + i * entsize
                d_tag, d_val = struct.unpack_from("<qQ", self.data, off)
                if d_tag == DT_NULL:
                    break
                if d_tag == DT_NEEDED:
                    cur = read_cstr(strtab, d_val).decode("utf-8", errors="replace")
                    if cur in rename_map:
                        plan_rewrite(str_sec["offset"], str_sec["size"], d_val, rename_map[cur], "DT_NEEDED")
                elif d_tag == DT_SONAME:
                    cur = read_cstr(strtab, d_val).decode("utf-8", errors="replace")
                    if cur in rename_map:
                        plan_rewrite(str_sec["offset"], str_sec["size"], d_val, rename_map[cur], "DT_SONAME")
                elif d_tag in (DT_RPATH, DT_RUNPATH):
                    cur = read_cstr(strtab, d_val).decode("utf-8", errors="replace")
                    if "com.termux" in cur:
                        tag_name = "DT_RPATH" if d_tag == DT_RPATH else "DT_RUNPATH"
                        plan_rewrite(str_sec["offset"], str_sec["size"], d_val, "$ORIGIN", tag_name)

        all_protected: List[Tuple[int, int, str]] = []
        for lst in protected.values():
            all_protected.extend(lst)

        planned_keys = sorted(planned.keys())
        for idx in range(len(planned_keys)):
            a_start, a_end = planned_keys[idx]
            if idx + 1 < len(planned_keys):
                b_start, b_end = planned_keys[idx + 1]
                if a_end > b_start:
                    raise RuntimeError(
                        f"{self.path.name}: overlapping planned rewrites "
                        f"[{a_start},{a_end}) and [{b_start},{b_end})"
                    )
            for p_start, p_end, p_label in all_protected:
                if a_start < p_end and p_start < a_end:
                    raise RuntimeError(
                        f"{self.path.name}: planned rewrite [{a_start},{a_end}) "
                        f"({planned[(a_start, a_end)][1]}) overlaps protected {p_label} "
                        f"[{p_start},{p_end})"
                    )

        for (start, end), (padded, desc) in planned.items():
            assert self.data[end] == 0
            self.data[start:end] = padded
            changes.append(desc)

        if changes:
            self.path.write_bytes(self.data)
        return changes


def is_elf_file(path: Path) -> bool:
    try:
        with path.open("rb") as fh:
            return fh.read(4) == ELFMAG
    except OSError:
        return False


def rename_versioned_so(name: str) -> str:
    if ".so." not in name:
        return name
    stem, ver = name.split(".so.", 1)
    new_name = f"{stem}_{ver.replace('.', '_')}.so"
    if len(new_name) != len(name):
        raise RuntimeError(f"Length mismatch renaming {name} -> {new_name}")
    return new_name


def find_lib_in_dirs(soname: str, search_dirs: List[Path]) -> Optional[Path]:
    for d in search_dirs:
        cand = d / soname
        if cand.exists() and cand.is_file():
            return cand
    return None


def main() -> int:
    pkgs: Dict[str, dict] = {}
    provides: Dict[str, List[str]] = {}

    for repo in REPOS:
        text, base = fetch_repo_index(repo)
        r_pkgs, r_prov = parse_packages(text, base, repo["name"])
        pkgs.update(r_pkgs)
        for k, v in r_prov.items():
            provides.setdefault(k, []).extend(v)

    if "mkvtoolnix" not in pkgs:
        print("ERROR: mkvtoolnix not found in Termux indexes", file=sys.stderr)
        return 1

    mkv_ver = pkgs["mkvtoolnix"].get("Version", "unknown")
    print(f"[repo] Resolved mkvtoolnix={mkv_ver} from {pkgs['mkvtoolnix']['_repo']}")

    roots = ["mkvtoolnix"]
    if "libc++" in pkgs:
        roots.append("libc++")

    selected_pkgs = resolve_dependencies(roots, pkgs, provides)
    print(f"[deps] Selected {len(selected_pkgs)} packages to fetch")

    with tempfile.TemporaryDirectory(prefix="mkvremux-natives-") as tmp:
        tmp_path = Path(tmp)
        deb_dir = tmp_path / "debs"
        sysroot = tmp_path / "sysroot"
        deb_dir.mkdir(parents=True, exist_ok=True)
        sysroot.mkdir(parents=True, exist_ok=True)

        for name in selected_pkgs:
            meta = pkgs[name]
            deb_file = deb_dir / f"{name}.deb"
            download_and_verify(meta, deb_file)
            extract_deb(deb_file, sysroot)

        usr_dir = locate_usr_dir(sysroot)
        rewritten_links = rewrite_termux_symlinks(sysroot, usr_dir)
        print(f"[sysroot] Extracted to {usr_dir} (rewrote {rewritten_links} Termux symlinks)")

        bin_dir = usr_dir / "bin"
        lib_dir = usr_dir / "lib"
        search_dirs = [lib_dir]
        for sub in sorted(lib_dir.iterdir()) if lib_dir.is_dir() else []:
            if sub.is_dir() and sub.name not in ("pkgconfig", "cmake", "python3.12"):
                search_dirs.append(sub)

        seed_bins: Dict[str, Path] = {}
        for bin_name in TARGET_BINARIES:
            bp = bin_dir / bin_name
            if not bp.exists():
                print(f"ERROR: missing expected binary {bp}", file=sys.stderr)
                return 1
            seed_bins[bin_name] = bp.resolve()

        skipped_system: Set[str] = set()
        missing: List[Tuple[str, str]] = []
        collected_libs: Dict[str, Path] = {}
        visited_paths: Set[Path] = set()

        queue: deque[Tuple[str, Path]] = deque(seed_bins.items())
        while queue:
            label, elf_path = queue.popleft()
            real = elf_path.resolve()
            if real in visited_paths:
                continue
            visited_paths.add(real)
            info = Elf64Info(real)
            needed, _soname, _rpaths = info.get_dyn_info()
            for dep in needed:
                if dep in ANDROID_SYSTEM_LIBS:
                    skipped_system.add(dep)
                    continue
                if dep in collected_libs:
                    continue
                found = find_lib_in_dirs(dep, search_dirs)
                if found is None:
                    missing.append((label, dep))
                    continue
                collected_libs[dep] = found.resolve()
                queue.append((dep, found.resolve()))

        if missing:
            print("ERROR: missing non-system DT_NEEDED libraries:", file=sys.stderr)
            for b, m in sorted(set(missing)):
                print(f"  MISSING: ({b}, {m})", file=sys.stderr)
            return 1

        rename_map: Dict[str, str] = {}
        for orig_name in sorted(collected_libs):
            if ".so." in orig_name:
                rename_map[orig_name] = rename_versioned_so(orig_name)
        for bin_name, out_name in TARGET_BINARIES.items():
            rename_map[bin_name] = out_name

        if OUT_DIR.exists():
            shutil.rmtree(OUT_DIR)
        OUT_DIR.mkdir(parents=True, exist_ok=True)

        for bin_name, out_name in TARGET_BINARIES.items():
            dst = OUT_DIR / out_name
            shutil.copy2(seed_bins[bin_name], dst)
            os.chmod(dst, 0o755)

        for orig_name, src_path in sorted(collected_libs.items()):
            out_name = rename_map.get(orig_name, orig_name)
            if not (out_name.startswith("lib") and out_name.endswith(".so")):
                raise RuntimeError(f"Output filename does not match lib*.so: {orig_name} -> {out_name}")
            dst = OUT_DIR / out_name
            shutil.copy2(src_path, dst)
            os.chmod(dst, 0o644)

        total_patches = 0
        for out_file in sorted(OUT_DIR.iterdir()):
            if not out_file.is_file():
                continue
            elf = Elf64Info(out_file)
            changes = elf.patch_in_place(rename_map)
            total_patches += len(changes)

        out_files = sorted(p for p in OUT_DIR.iterdir() if p.is_file())
        out_names = {p.name for p in out_files}
        for p in out_files:
            if not (p.name.startswith("lib") and p.name.endswith(".so")):
                raise RuntimeError(f"Invalid output filename: {p.name}")
            if not is_elf_file(p):
                raise RuntimeError(f"Output file is not ELF: {p.name}")

        post_missing: List[Tuple[str, str]] = []
        for p in out_files:
            elf = Elf64Info(p)
            needed, _soname, _rpaths = elf.get_dyn_info()
            for dep in needed:
                if dep in ANDROID_SYSTEM_LIBS:
                    continue
                if dep not in out_names:
                    post_missing.append((p.name, dep))

        if post_missing:
            print("ERROR: dangling non-system DT_NEEDED after patching:", file=sys.stderr)
            for b, m in sorted(set(post_missing)):
                print(f"  DANGLING: ({b}, {m})", file=sys.stderr)
            return 1

        total_bytes = sum(p.stat().st_size for p in out_files)
        raw_mb = total_bytes / (1024 * 1024)
        has_platform_ns = "libtermux-platform-ns.so" in out_names

        print(f"OK | mkvtoolnix={mkv_ver} | files={len(out_files)} | raw={raw_mb:.2f} MB")
        print(f"PATCHES_APPLIED: {total_patches}")
        print(f"SKIPPED_ANDROID_SYSTEM_LIBS: {', '.join(sorted(skipped_system))}")
        print(f"LIBTERMUX_PLATFORM_NS_INCLUDED: {has_platform_ns}")
        so_renames = {k: v for k, v in sorted(rename_map.items()) if ".so." in k}
        print(f"SO_RENAMES ({len(so_renames)}):")
        for old, new in so_renames.items():
            print(f"  {old} -> {new}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
