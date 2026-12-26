# PalmForge project operations: bash -c "$(this file)" palmforge OP SLUG [ARG]
# Arguments arrive as positional parameters and are never pasted into the script.
# PALMFORGE_INPUT (one line on stdin) carries a Git token or an imported ZIP; it is never in argv.
set -u
op=${1:-}; slug=${2:-}; arg=${3:-}
die() { echo "$*" >&2; exit 1; }
need() { command -v "$1" >/dev/null || die "$1 is not installed. Run in Termux: pkg install $1"; }
if [[ $op == diagnostics ]]; then
  [[ $slug =~ ^[a-z0-9][a-z0-9-]*$ ]] || die "Invalid project folder name."
else
  [[ $slug =~ ^[a-z0-9][a-z0-9-]*$ && $slug != default ]] || die "Invalid project folder name."
fi
root="$HOME/projects"; dir="$root/$slug"; state="$HOME/.palmforge"
mkdir -p "$root" "$state"
chmod 700 "$state" 2>/dev/null || true
export GIT_TERMINAL_PROMPT=0

inside() { # resolve a path and refuse anything outside the project, symlinks included
  local base real
  base=$(realpath "$dir") || exit 1
  real=$(realpath "$dir/$1" 2>/dev/null) || die "Not found."
  [[ $real == "$base" || $real == "$base"/* ]] || die "That path is outside the project."
  printf '%s' "$real"
}
entered() { cd "$dir" 2>/dev/null || die "Project folder is missing."; }
repo() { need git; entered; [[ -d .git ]] || die "This project has no Git repository."; }

# Git never receives the token as an argument or in the URL. The askpass helper reads it from the environment.
git_auth() {
  [[ -n ${PALMFORGE_INPUT:-} ]] || return 0
  local ask="$state/askpass.sh"
  printf '%s\n' '#!/bin/sh' 'case "$1" in *Username*) echo x-access-token ;; *) printf "%s\n" "$GIT_TOKEN" ;; esac' > "$ask"
  chmod 700 "$ask"
  export GIT_TOKEN="$PALMFORGE_INPUT" GIT_ASKPASS="$ask"
  trap 'rm -f -- "$state/askpass.sh"' EXIT
}

clean_https() { # https:// only, no whitespace, query/fragment or embedded username/password/token
  [[ $arg == https://* ]] || die "Use an https:// address."
  [[ $arg != *[[:space:]]* ]] || die "The address contains whitespace."
  local rest=${arg#https://}
  [[ $rest == *@* ]] && die "Do not put a username or token in the address. Save a GitHub token instead."
  [[ $rest != *[?#]* ]] || die "Remove the query or fragment from the address."
  return 0
}

# ---- Project Time Machine: local, bounded snapshots under ~/.palmforge/snapshots/<slug> ----
# Excluded at any depth: .git, node_modules, .gradle, __pycache__, .pytest_cache, .mypy_cache,
# .venv, venv, .tox, .next, .nuxt, .cache, .parcel-cache, .turbo, build, dist, target, coverage, .idea.
# Limits: 1000 files, 20 MB per file, 100 MB total/archive, depth 20, name 512, segment 255,
# compression ratio 100, 20 snapshots / 200 MB storage per project.
tm_snaproot="$state/snapshots/$slug"
TM_ERR=""
TM_EXCLUDED_DESC=".git, node_modules, .gradle, __pycache__, .pytest_cache, .mypy_cache, .venv, venv, .tox, .next, .nuxt, .cache, .parcel-cache, .turbo, build, dist, target, coverage, .idea"

tm_valid_id() { [[ ${1:-} =~ ^s-[0-9]{8}-[0-9]{6}-[0-9a-f]{8}$ ]]; }
tm_fail() { TM_ERR="$*"; return 1; }
tm_clean_text() {
  printf '%s' "${1:-}" | tr '\r\n\t' '   ' | tr -d '\000-\037\177' | cut -c1-200
}
tm_sha256_file() {
  local h
  h=$(sha256sum -- "$1" 2>/dev/null) || return 1
  h=${h%% *}
  [[ $h =~ ^[0-9a-f]{64}$ ]] || return 1
  printf '%s' "$h"
}
tm_read_meta() {
  local file="$1" k v
  TM_ID="" TM_CREATED="" TM_FILES="" TM_TOTAL="" TM_ARCHIVE_BYTES="" TM_NAME="" TM_DESC="" TM_ARCHIVE_SHA="" TM_MANIFEST_SHA=""
  [[ -f $file && ! -L $file ]] || return 1
  while IFS='=' read -r k v || [[ -n ${k:-} ]]; do
    case ${k:-} in
      id) TM_ID=$v ;;
      created) TM_CREATED=$v ;;
      description) TM_DESC=$v ;;
      name) TM_NAME=$v ;;
      files) TM_FILES=$v ;;
      total_bytes) TM_TOTAL=$v ;;
      archive_bytes) TM_ARCHIVE_BYTES=$v ;;
      archive_sha256) TM_ARCHIVE_SHA=$v ;;
      manifest_sha256) TM_MANIFEST_SHA=$v ;;
    esac
  done < "$file"
  tm_valid_id "$TM_ID" || return 1
  [[ $TM_CREATED =~ ^[0-9]+$ && $TM_FILES =~ ^[0-9]+$ && $TM_TOTAL =~ ^[0-9]+$ && $TM_ARCHIVE_BYTES =~ ^[0-9]+$ ]] || return 1
  [[ -n $TM_NAME && $TM_ARCHIVE_SHA =~ ^[0-9a-f]{64}$ && $TM_MANIFEST_SHA =~ ^[0-9a-f]{64}$ ]] || return 1
  return 0
}
tm_load_snapshot() {
  local d="$1" expected="${2:-}"
  [[ -d $d && ! -L $d && -f $d/complete && ! -L $d/complete && -f $d/meta && ! -L $d/meta && -f $d/files.tsv && ! -L $d/files.tsv && -f $d/snapshot.zip && ! -L $d/snapshot.zip ]] || return 1
  tm_read_meta "$d/meta" || return 1
  [[ -z $expected || $TM_ID == "$expected" ]] || return 1
  return 0
}

# Validates manifest lines (sha256<TAB>path) and archive names with the same path safety rules as ZipGuard.
tm_validate_manifest() {
  local file="$1"
  awk -F '\t' '
    BEGIN { reason=0; count=0 }
    {
      if (reason) next
      if (NF != 2) { reason=2; exit }
      hash=$1; name=$2
      if (length(hash) != 64 || hash !~ /^[0-9a-f]+$/) { reason=2; exit }
      if (name == "" || length(name) > 512) { reason=2; exit }
      if (name ~ /[\001-\037\177]/ || index(name, "\\") > 0 || index(name, ":") > 0) { reason=2; exit }
      if (substr(name, length(name), 1) == "/") { reason=2; exit }
      n=split(name, parts, "/")
      if (n == 0 || n > 20) { reason=2; exit }
      for (i=1; i<=n; i++) {
        p=parts[i]
        if (p == "" || p == "." || p == ".." || length(p) > 255) { reason=2; exit }
        if (tolower(p) == ".git") { reason=2; exit }
      }
      key=tolower(name)
      if (key in seen) { reason=2; exit }
      seen[key]=1
      count++
    }
    END { if (reason) exit reason; print count }
  ' "$file"
}
tm_validate_archive_names() {
  local file="$1"
  awk '
    BEGIN { reason=0; count=0 }
    {
      if (reason) next
      name=$0
      if (name == "" || length(name) > 512) { reason=2; exit }
      if (name ~ /[\001-\037\177]/ || index(name, "\\") > 0 || index(name, ":") > 0) { reason=2; exit }
      if (substr(name, length(name), 1) == "/") { reason=2; exit }
      n=split(name, parts, "/")
      if (n == 0 || n > 20) { reason=2; exit }
      for (i=1; i<=n; i++) {
        p=parts[i]
        if (p == "" || p == "." || p == ".." || length(p) > 255) { reason=2; exit }
        if (tolower(p) == ".git") { reason=2; exit }
      }
      key=tolower(name)
      if (key in seen) { reason=2; exit }
      seen[key]=1
      count++
    }
    END { if (reason) exit reason; print count }
  ' "$file"
}

tm_verify_impl() {
  local d="$1" scratch="$2" archive="$1/snapshot.zip" manifest="$1/files.tsv"
  local sz sha msha rc mcount acount atotal ncount
  [[ -f $archive && ! -L $archive && -f $manifest && ! -L $manifest ]] || tm_fail "Snapshot files are missing." || return 1
  sz=$(stat -c %s -- "$archive" 2>/dev/null) || tm_fail "Snapshot archive is unreadable." || return 1
  [[ $sz == "$TM_ARCHIVE_BYTES" ]] || tm_fail "Snapshot archive size does not match its metadata." || return 1
  sha=$(tm_sha256_file "$archive") || tm_fail "Snapshot archive is unreadable." || return 1
  [[ $sha == "$TM_ARCHIVE_SHA" ]] || tm_fail "Snapshot archive failed its SHA-256 integrity check." || return 1
  msha=$(tm_sha256_file "$manifest") || tm_fail "Snapshot file manifest is unreadable." || return 1
  [[ $msha == "$TM_MANIFEST_SHA" ]] || tm_fail "Snapshot file manifest failed its integrity check." || return 1

  tm_validate_manifest "$manifest" > "$scratch/mcount" || tm_fail "Snapshot file manifest is invalid or contains unsafe paths." || return 1
  read -r mcount < "$scratch/mcount"
  [[ $mcount == "$TM_FILES" ]] || tm_fail "Snapshot file manifest count does not match its metadata." || return 1

  if [[ $TM_FILES == "0" ]]; then
    [[ -s $manifest ]] && { tm_fail "Snapshot manifest should be empty for an empty project."; return 1; }
    [[ $TM_ARCHIVE_BYTES == "22" ]] || { tm_fail "Empty snapshot archive has an unexpected size."; return 1; }
    unzip -Z -l "$archive" 2>/dev/null | grep -q 'number of entries: 0' || { tm_fail "Snapshot archive is not a valid empty archive."; return 1; }
    return 0
  fi
  [[ -s $manifest ]] || { tm_fail "Snapshot manifest is empty."; return 1; }
  unzip -t "$archive" >/dev/null 2>&1 || { tm_fail "Snapshot archive is corrupted or unreadable."; return 1; }
  unzip -Z -l "$archive" > "$scratch/zl" 2>/dev/null || { tm_fail "Snapshot archive listing failed."; return 1; }
  awk '
    BEGIN { reason=0; count=0; total=0 }
    $1 ~ /^-[-rwxstST]+$/ && $2 ~ /^[0-9]+\.[0-9]+$/ {
      if (reason) next
      mode=$1; len=$4+0; comp=$6+0; count++; total+=len
      if (mode !~ /^-/) { reason=2; exit }
      if (len > 20000000) { reason=3; exit }
      if (total > 100000000) { reason=4; exit }
      if (len > 0 && comp <= 0) { reason=5; exit }
      if (len > 65536 && comp > 0 && len / comp > 100) { reason=6; exit }
    }
    END {
      if (reason) exit reason
      printf "%d %d\n", count, total
    }
  ' "$scratch/zl" > "$scratch/stats" || { tm_fail "Snapshot archive exceeds size, entry, depth or compression-ratio limits, or has unsupported entry types."; return 1; }
  read -r acount atotal < "$scratch/stats"
  [[ $acount == "$TM_FILES" ]] || { tm_fail "Snapshot archive entry count does not match its metadata."; return 1; }
  [[ $atotal == "$TM_TOTAL" ]] || { tm_fail "Snapshot archive size does not match its metadata."; return 1; }
  unzip -Z1 "$archive" > "$scratch/names" 2>/dev/null || { tm_fail "Snapshot archive listing failed."; return 1; }
  tm_validate_archive_names "$scratch/names" > "$scratch/ncount" || { tm_fail "Snapshot archive contains unsafe paths or unsupported entries."; return 1; }
  read -r ncount < "$scratch/ncount"
  [[ $ncount == "$TM_FILES" ]] || { tm_fail "Snapshot archive entry count does not match its file manifest."; return 1; }
  awk -F '\t' '{print $2}' "$manifest" > "$scratch/mpaths_raw" || { tm_fail "Snapshot manifest could not be read."; return 1; }
  LC_ALL=C sort "$scratch/mpaths_raw" > "$scratch/mpaths"
  LC_ALL=C sort "$scratch/names" > "$scratch/spaths"
  cmp -s "$scratch/mpaths" "$scratch/spaths" || { tm_fail "Snapshot archive contents do not match its file manifest."; return 1; }
  return 0
}
tm_verify_snapshot() {
  local d="$1" expected="${2:-}" scratch rc=0
  tm_load_snapshot "$d" "$expected" || { TM_ERR="Snapshot is missing, incomplete or has invalid metadata."; return 1; }
  scratch=$(mktemp -d "$state/.tm-verify.XXXXXX" 2>/dev/null) || { TM_ERR="Could not create a temporary folder."; return 1; }
  tm_verify_impl "$d" "$scratch" || rc=$?
  rm -rf -- "$scratch"
  return $rc
}

tm_verify_extracted() {
  local src="$1" stage="$2" scratch rc=0 base actual
  tm_load_snapshot "$src" "" || { TM_ERR="Snapshot metadata is unavailable."; return 1; }
  scratch=$(mktemp -d "$state/.tm-extract.XXXXXX" 2>/dev/null) || { TM_ERR="Could not create a temporary folder."; return 1; }
  if [[ -n $(find "$stage" -mindepth 1 ! -type f ! -type d -print -quit 2>/dev/null) ]]; then
    TM_ERR="Restored files contain a symlink or special file."
    rc=1
  fi
  if [[ $rc == 0 ]]; then
    base=$(realpath "$stage" 2>/dev/null) || { TM_ERR="Could not resolve staging folder."; rc=1; }
  fi
  if [[ $rc == 0 && -n $(find "$stage" -type f -exec realpath {} + 2>/dev/null | awk -v b="$base" 'index($0, b "/") != 1 { print; exit }') ]]; then
    TM_ERR="A restored file resolved outside the staging folder."
    rc=1
  fi
  if [[ $rc == 0 ]]; then
    find "$stage" -type f -exec stat -c %s {} + 2>/dev/null | awk '{s+=$1; n++} END { print n+0, s+0 }' > "$scratch/actual_stats"
    read -r acount atotal < "$scratch/actual_stats"
    if [[ $acount != "$TM_FILES" || $atotal != "$TM_TOTAL" ]]; then
      TM_ERR="Restored file count or size does not match the snapshot metadata."
      rc=1
    fi
  fi
  if [[ $rc == 0 ]]; then
    ( cd "$stage" && find . -type f -print | sed 's|^\./||' ) 2>/dev/null | LC_ALL=C sort > "$scratch/actual_paths"
    awk -F '\t' '{print $2}' "$src/files.tsv" 2>/dev/null | LC_ALL=C sort > "$scratch/expected_paths"
    cmp -s "$scratch/actual_paths" "$scratch/expected_paths" || { TM_ERR="Restored file paths do not match the snapshot manifest."; rc=1; }
  fi
  if [[ $rc == 0 ]]; then
    while IFS=$'\t' read -r hash rel; do
      [[ -n ${rel:-} ]] || { TM_ERR="Snapshot manifest has an empty path."; rc=1; break; }
      actual="$stage/$rel"
      if [[ ! -f $actual || -L $actual ]]; then TM_ERR="A restored file is missing: $rel"; rc=1; break; fi
      local h
      h=$(tm_sha256_file "$actual") || { TM_ERR="Could not verify a restored file: $rel"; rc=1; break; }
      if [[ $h != "$hash" ]]; then TM_ERR="Restored file failed its SHA-256 check: $rel"; rc=1; break; fi
    done < "$src/files.tsv"
  fi
  rm -rf -- "$scratch"
  return $rc
}

# Moves preserved entries (.git and excluded generated folders) from [from] to [to].
tm_move_preserved() {
  local from="$1" to="$2" scratch p rel rc=0
  scratch=$(mktemp -d "$state/.tm-move.XXXXXX" 2>/dev/null) || return 1
  if ! find "$from" -mindepth 1 \( -name .git -o -type d \( -name node_modules -o -name .gradle -o -name __pycache__ -o -name .pytest_cache -o -name .mypy_cache -o -name .venv -o -name venv -o -name .tox -o -name .next -o -name .nuxt -o -name .cache -o -name .parcel-cache -o -name .turbo -o -name build -o -name dist -o -name target -o -name coverage -o -name .idea \) \) -prune -print0 > "$scratch/list" 2>/dev/null; then
    rm -rf -- "$scratch"
    return 1
  fi
  while IFS= read -r -d '' p; do
    rel=${p#"$from"/}
    if [[ -e $to/$rel || -L $to/$rel ]]; then rc=1; break; fi
    mkdir -p -- "$to/$(dirname -- "$rel")" || { rc=1; break; }
    mv -- "$p" "$to/$rel" || { rc=1; break; }
  done < "$scratch/list"
  rm -rf -- "$scratch"
  return $rc
}

# Builds the archive from a sorted path list; falls back to Python's zipfile when zip is not installed in Termux.
tm_make_zip() {
  local archive="$1" list="$2"
  if command -v zip >/dev/null 2>&1; then
    zip -q -X "$archive" -@ < "$list"
  elif command -v python3 >/dev/null 2>&1; then
    python3 - "$archive" "$list" <<'PY'
import sys
import zipfile

archive, list_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED, allowZip64=False) as zf:
    with open(list_path, "r", encoding="utf-8", errors="surrogateescape") as rows:
        for line in rows:
            name = line.rstrip("\n")
            if name:
                zf.write(name, arcname=name)
PY
  else
    die "zip is not installed. Run in Termux: pkg install zip"
  fi
}

TM_PREVIEW_MAX_BYTES=65536

# Reads one member into [out] without trusting archive paths. Prints ok|large to stdout.
tm_preview_state_and_file() {
  local archive="$1" rel="$2" out="$3" sz scratch
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$archive" "$rel" "$out" "$TM_PREVIEW_MAX_BYTES" <<'PY'
import sys
import zipfile

archive, rel, out, limit = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])
try:
    with zipfile.ZipFile(archive, "r") as zf:
        info = zf.getinfo(rel)
        if info.file_size < 0 or info.file_size > limit:
            print("large")
            sys.exit(0)
        written = 0
        with zf.open(info, "r") as src, open(out, "wb") as dst:
            while True:
                chunk = src.read(16384)
                if not chunk:
                    break
                written += len(chunk)
                if written > limit:
                    dst.close()
                    open(out, "wb").close()
                    print("large")
                    sys.exit(0)
                dst.write(chunk)
        print("ok")
except Exception:
    print("error")
    sys.exit(1)
PY
    return $?
  fi
  scratch=$(mktemp -d "$state/.tm-member.XXXXXX" 2>/dev/null) || { echo "error"; return 1; }
  if ! ( cd "$scratch" && unzip -qq "$archive" -d "$scratch" ) >/dev/null 2>&1; then
    rm -rf -- "$scratch"
    echo "error"
    return 1
  fi
  if [[ ! -f $scratch/$rel || -L $scratch/$rel ]]; then
    rm -rf -- "$scratch"
    echo "error"
    return 1
  fi
  sz=$(stat -c %s -- "$scratch/$rel" 2>/dev/null) || { rm -rf -- "$scratch"; echo "error"; return 1; }
  if (( sz > TM_PREVIEW_MAX_BYTES )); then
    rm -rf -- "$scratch"
    echo "large"
    return 0
  fi
  if ! cp -- "$scratch/$rel" "$out"; then
    rm -rf -- "$scratch"
    echo "error"
    return 1
  fi
  rm -rf -- "$scratch"
  echo "ok"
  return 0
}

tm_preview_b64() {
  local file="$1" encoded
  if command -v base64 >/dev/null 2>&1; then
    encoded=$(base64 < "$file" 2>/dev/null | tr -d '\r\n') || return 1
    printf '%s' "$encoded"
    return 0
  fi
  if command -v python3 >/dev/null 2>&1; then
    python3 -c 'import base64,sys; sys.stdout.write(base64.b64encode(open(sys.argv[1],"rb").read()).decode("ascii"))' "$file" 2>/dev/null || return 1
    return 0
  fi
  return 1
}

# Prints the bounded before/after contents of one changed path for the side-by-side viewer.
tm_preview_internal() (
  local spec="${1:-}" a_id b_id path rest da db old_hash new_hash scratch old_state new_state old_b64 new_b64 got
  [[ $spec == *" "* ]] || die "Choose two snapshots and a file path."
  a_id=${spec%% *}; rest=${spec#* }
  [[ $rest == *" "* ]] || die "Choose two snapshots and a file path."
  b_id=${rest%% *}; path=${rest#* }
  tm_valid_id "$a_id" && tm_valid_id "$b_id" || die "Invalid snapshot identifier."
  [[ $a_id != "$b_id" ]] || die "Choose two different snapshots."
  [[ -n $path && $path != *$'\n'* && $path != *$'\t'* && $path != *$'\r'* ]] || die "Invalid file path."
  da="$tm_snaproot/$a_id"; db="$tm_snaproot/$b_id"
  tm_load_snapshot "$da" "$a_id" || die "Snapshot $a_id was not found or is incomplete."
  tm_load_snapshot "$db" "$b_id" || die "Snapshot $b_id was not found or is incomplete."
  tm_verify_snapshot "$da" "$a_id" || die "Snapshot $a_id failed integrity validation: $TM_ERR"
  tm_verify_snapshot "$db" "$b_id" || die "Snapshot $b_id failed integrity validation: $TM_ERR"
  old_hash=$(awk -F '\t' -v p="$path" '$2 == p {print $1; exit}' "$da/files.tsv" 2>/dev/null) || die "Could not read the snapshot manifest."
  new_hash=$(awk -F '\t' -v p="$path" '$2 == p {print $1; exit}' "$db/files.tsv" 2>/dev/null) || die "Could not read the snapshot manifest."
  [[ -n $old_hash || -n $new_hash ]] || die "File is not part of either snapshot."
  [[ -z $old_hash || -z $new_hash || $old_hash != "$new_hash" ]] || die "File is unchanged between these snapshots."
  scratch=$(mktemp -d "$state/.tm-preview.XXXXXX" 2>/dev/null) || die "Could not create a temporary folder."
  trap 'rm -rf -- "$scratch" 2>/dev/null || true' EXIT
  old_state=missing; new_state=missing; old_b64=""; new_b64=""
  if [[ -n $old_hash ]]; then
    old_state=$(tm_preview_state_and_file "$da/snapshot.zip" "$path" "$scratch/old") || die "Could not read the file preview from snapshot $a_id."
    if [[ $old_state == "ok" ]]; then
      got=$(tm_sha256_file "$scratch/old") || die "Could not verify the file preview."
      [[ $got == "$old_hash" ]] || die "A snapshot file failed its SHA-256 integrity check."
      old_b64=$(tm_preview_b64 "$scratch/old") || die "Could not encode the file preview."
    elif [[ $old_state != "large" ]]; then
      die "Could not read the file preview from snapshot $a_id."
    fi
  fi
  if [[ -n $new_hash ]]; then
    new_state=$(tm_preview_state_and_file "$db/snapshot.zip" "$path" "$scratch/new") || die "Could not read the file preview from snapshot $b_id."
    if [[ $new_state == "ok" ]]; then
      got=$(tm_sha256_file "$scratch/new") || die "Could not verify the file preview."
      [[ $got == "$new_hash" ]] || die "A snapshot file failed its SHA-256 integrity check."
      new_b64=$(tm_preview_b64 "$scratch/new") || die "Could not encode the file preview."
    elif [[ $new_state != "large" ]]; then
      die "Could not read the file preview from snapshot $b_id."
    fi
  fi
  printf 'TM_PREVIEW\nOLD\t%s\t%s\nNEW\t%s\t%s\nTM_PREVIEW_END\n' "$old_state" "$old_b64" "$new_state" "$new_b64"
)

TM_RESTORE_STAGE=""
TM_RESTORE_OLD=""
TM_RESTORE_OLD_DISPOSABLE=0
tm_restore_cleanup() {
  if [[ -n ${TM_RESTORE_STAGE:-} ]]; then rm -rf -- "$TM_RESTORE_STAGE" 2>/dev/null || true; fi
  if [[ ${TM_RESTORE_OLD_DISPOSABLE:-0} == "1" && -n ${TM_RESTORE_OLD:-} ]]; then rm -rf -- "$TM_RESTORE_OLD" 2>/dev/null || true; fi
}
tm_rollback_restore() {
  local old="$1" stage="$2"
  TM_RESTORE_OLD_DISPOSABLE=0
  if [[ -d $stage ]]; then
    if ! tm_move_preserved "$stage" "$old"; then
      echo "Rollback could not move preserved folders back. Original files are at $old and some preserved entries may remain in $stage." >&2
      TM_RESTORE_STAGE=""
      return 1
    fi
  fi
  if [[ -d $stage ]]; then rm -rf -- "$stage" 2>/dev/null || true; fi
  TM_RESTORE_STAGE=""
  if [[ -d $old ]]; then
    if mv -- "$old" "$dir"; then
      TM_RESTORE_OLD=""
      return 0
    fi
    echo "Rollback could not move $old back to $dir. Original files remain at $old." >&2
    return 1
  fi
  return 1
}

# Creates one snapshot atomically and prints only its ID. Errors go to stderr and return non-zero.
tm_create_internal() (
  local desc="$1" tmp="" scratch="" id="" list="" raw="" err="" manifest="" archive="" meta="" complete="" special=""
  local existing_count=0 existing_bytes=0 d b f sz h total=0 count=0 archive_bytes=0 archive_sha="" manifest_sha="" created="" name=""
  trap '[[ -n ${tmp:-} ]] && rm -rf -- "$tmp" 2>/dev/null || true; [[ -n ${scratch:-} ]] && rm -rf -- "$scratch" 2>/dev/null || true' EXIT

  [[ -d $dir && ! -L $dir ]] || die "Project folder is missing. Create or copy the project into Termux first."
  desc=$(tm_clean_text "$desc")
  mkdir -p "$tm_snaproot" || die "Could not create the snapshot storage folder."
  chmod 700 "$state/snapshots" "$tm_snaproot" 2>/dev/null || true

  find "$tm_snaproot" -mindepth 1 -maxdepth 1 -type d -name '.tmp-*' -mmin +1440 -exec rm -rf -- {} + 2>/dev/null || true

  for d in "$tm_snaproot"/s-*; do
    [[ -d $d && ! -L $d ]] || continue
    local did=${d##*/}
    tm_valid_id "$did" || continue
    [[ -f $d/complete && ! -L $d/complete && -f $d/meta && -f $d/snapshot.zip ]] || continue
    b=$(stat -c %s -- "$d/snapshot.zip" 2>/dev/null) || continue
    existing_count=$((existing_count + 1))
    existing_bytes=$((existing_bytes + b))
  done
  if (( existing_count >= 20 )); then
    die "Snapshot limit reached (20 snapshots per project). Delete old snapshots to make room. Nothing was deleted automatically."
  fi

  id=""
  local attempt
  for attempt in 1 2 3 4 5; do
    local rand
    rand=$(od -An -N4 -tx1 /dev/urandom 2>/dev/null | tr -d ' \n')
    id="s-$(date -u +%Y%m%d-%H%M%S 2>/dev/null)-${rand}"
    tm_valid_id "$id" || die "Could not generate a valid snapshot identifier."
    [[ ! -e $tm_snaproot/$id && ! -L $tm_snaproot/$id ]] && break
    id=""
  done
  [[ -n $id ]] || die "Could not create a unique snapshot identifier."

  scratch=$(mktemp -d "$state/.tm-work.XXXXXX" 2>/dev/null) || die "Could not create a temporary folder."
  ( umask 077; mkdir -p "$tm_snaproot/.tmp-$id" ) || die "Could not create a temporary snapshot folder."
  tmp="$tm_snaproot/.tmp-$id"
  chmod 700 "$tmp" || die "Could not secure the snapshot folder."
  list="$scratch/list"; raw="$scratch/raw"; err="$scratch/err"; special="$scratch/special"
  manifest="$tmp/files.tsv"; archive="$tmp/snapshot.zip"; meta="$tmp/meta"; complete="$tmp/complete"

  if ! ( cd "$dir" && find . -mindepth 1 \( -type d \( -name .git -o -name node_modules -o -name .gradle -o -name __pycache__ -o -name .pytest_cache -o -name .mypy_cache -o -name .venv -o -name venv -o -name .tox -o -name .next -o -name .nuxt -o -name .cache -o -name .parcel-cache -o -name .turbo -o -name build -o -name dist -o -name target -o -name coverage -o -name .idea \) -prune \) -o \( -type f -print \) ) > "$raw" 2> "$err"; then
    die "Could not read the whole project folder: $(head -c 200 "$err" 2>/dev/null | tr '\n' ' ')"
  fi
  if [[ -s $err ]]; then die "Could not read the whole project folder: $(head -c 200 "$err" 2>/dev/null | tr '\n' ' ')"; fi
  if ! ( cd "$dir" && find . -mindepth 1 \( -type d \( -name .git -o -name node_modules -o -name .gradle -o -name __pycache__ -o -name .pytest_cache -o -name .mypy_cache -o -name .venv -o -name venv -o -name .tox -o -name .next -o -name .nuxt -o -name .cache -o -name .parcel-cache -o -name .turbo -o -name build -o -name dist -o -name target -o -name coverage -o -name .idea \) -prune \) -o \( ! -type f -a ! -type d -print \) ) > "$special" 2>> "$err"; then
    die "Could not inspect the whole project folder."
  fi
  if [[ -s $err ]]; then die "Could not read the whole project folder: $(head -c 200 "$err" 2>/dev/null | tr '\n' ' ')"; fi
  if [[ -s $special ]]; then die "Snapshot refused: the project contains a symlink or special file. Only regular files and folders are supported."; fi

  sed 's|^\./||' "$raw" > "$list" || die "Could not read the project file list."
  LC_ALL=C sort "$list" -o "$list" || die "Could not sort the project file list."

  local name_rc=0
  awk '
    BEGIN { reason=0; count=0 }
    {
      if (reason) next
      name=$0
      if (name == "" || length(name) > 512) { reason=2; exit }
      if (name ~ /[\001-\037\177]/ || index(name, "\\") > 0 || index(name, ":") > 0) { reason=2; exit }
      n=split(name, parts, "/")
      if (n == 0) { reason=2; exit }
      if (n > 20) { reason=3; exit }
      for (i=1; i<=n; i++) {
        p=parts[i]
        if (p == "" || p == "." || p == ".." || length(p) > 255) { reason=2; exit }
        if (tolower(p) == ".git") { reason=2; exit }
      }
      key=tolower(name)
      if (key in seen) { reason=2; exit }
      seen[key]=1
      count++
    }
    END { if (reason) exit reason; print count }
  ' "$list" > "$scratch/count" 2>/dev/null || name_rc=$?
  if [[ $name_rc == 3 ]]; then die "Snapshot refused: a folder is nested deeper than the 20-level limit."; fi
  if [[ $name_rc != 0 ]]; then die "Snapshot refused: the project contains an unsafe or unsupported file name."; fi
  count=$(cat "$scratch/count" 2>/dev/null || echo 0)
  [[ $count =~ ^[0-9]+$ ]] || die "Could not count project files."
  if (( count > 1000 )); then die "Snapshot refused: project has more than 1000 files. Reduce the project size or add generated folders to the excluded list."; fi

  : > "$manifest" || die "Could not write the snapshot manifest."
  while IFS= read -r f; do
    [[ -n ${f:-} ]] || continue
    if [[ ! -f $dir/$f || -L $dir/$f || ! -r $dir/$f ]]; then
      die "Snapshot failed: could not read file $f. Incomplete snapshots are not saved."
    fi
    sz=$(stat -c %s -- "$dir/$f" 2>/dev/null) || die "Snapshot failed: could not read file $f. Incomplete snapshots are not saved."
    if (( sz > 20000000 )); then die "Snapshot refused: file $f is larger than the 20 MB per-file limit."; fi
    total=$((total + sz))
    if (( total > 100000000 )); then die "Snapshot refused: project exceeds the 100 MB snapshot limit."; fi
    h=$(tm_sha256_file "$dir/$f") || die "Snapshot failed: could not read file $f. Incomplete snapshots are not saved."
    printf '%s\t%s\n' "$h" "$f" >> "$manifest" || die "Could not write the snapshot manifest."
  done < "$list"
  chmod 600 "$manifest" 2>/dev/null || true

  if (( count == 0 )); then
    printf 'PK\005\006\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' > "$archive" || die "Could not create an empty snapshot archive."
  else
    ( cd "$dir" && tm_make_zip "$archive" "$list" ) || die "Could not create the snapshot archive."
  fi
  chmod 600 "$archive" 2>/dev/null || true
  archive_bytes=$(stat -c %s -- "$archive" 2>/dev/null) || die "Could not read the snapshot archive size."
  if (( archive_bytes > 100000000 )); then die "Snapshot refused: archive exceeds the 100 MB limit."; fi
  if (( existing_bytes + archive_bytes > 200000000 )); then
    die "Snapshot storage limit reached (200 MB per project). Delete old snapshots to make room. Nothing was deleted automatically."
  fi
  archive_sha=$(tm_sha256_file "$archive") || die "Could not hash the snapshot archive."
  manifest_sha=$(tm_sha256_file "$manifest") || die "Could not hash the snapshot manifest."
  created=$(date +%s 2>/dev/null)
  [[ $created =~ ^[0-9]+$ ]] || die "Could not read the clock."
  name="Snapshot ${id#s-}"
  {
    printf 'id=%s\n' "$id"
    printf 'created=%s\n' "$created"
    printf 'name=%s\n' "$name"
    printf 'description=%s\n' "$desc"
    printf 'files=%s\n' "$count"
    printf 'total_bytes=%s\n' "$total"
    printf 'archive_bytes=%s\n' "$archive_bytes"
    printf 'archive_sha256=%s\n' "$archive_sha"
    printf 'manifest_sha256=%s\n' "$manifest_sha"
  } > "$meta" || die "Could not write snapshot metadata."
  printf '1\n' > "$complete" || die "Could not complete the snapshot."
  chmod 600 "$meta" "$complete" 2>/dev/null || true
  chmod 700 "$tmp" 2>/dev/null || true

  if ! tm_verify_snapshot "$tmp" "$id"; then die "$TM_ERR"; fi
  mv -- "$tmp" "$tm_snaproot/$id" || die "Could not finalize the snapshot."
  tmp=""
  printf '%s\n' "$id"
)

# ---- Structured, read-only capability diagnostics for the execution router ----
# Only fixed, read-only probes run here. Nothing from the project is executed or sourced.
diag_b64_file() {
  local f="$1" max="$2" size
  [[ -f $f && ! -L $f ]] || return 1
  command -v base64 >/dev/null 2>&1 || return 1
  size=$(wc -c <"$f" 2>/dev/null | tr -d ' ') || return 1
  [[ $size =~ ^[0-9]+$ && $size -le $max ]] || return 1
  base64 < "$f" 2>/dev/null | tr -d '\r\n'
}
diag_try() {
  if command -v timeout >/dev/null 2>&1; then timeout 3 "$@" 2>&1 | head -n 1
  else "$@" 2>&1 | head -n 1; fi
}
diag_version_b64() {
  local tool="$1" v=""
  case $tool in
    java|javac) v=$(diag_try "$tool" -version) ;;
    go) v=$(diag_try "$tool" version) ;;
    mvn) v=$(diag_try "$tool" -version) ;;
    unzip) v=$(diag_try "$tool" -v) ;;
    proot-distro|pkg) v="installed" ;;
    *) v=$(diag_try "$tool" --version) ;;
  esac
  v=$(printf '%s' "${v:-}" | tr '\r\n\t' '   ' | tr -d '\000-\037\177' | cut -c1-80)
  printf '%s' "$v" | base64 2>/dev/null | tr -d '\r\n'
}
# ---- Code editor helpers (used by efile-* operations below) ----
efile_meta() { # $1 regular non-symlink file
  local f="$1" size mtime h
  size=$(stat -c %s -- "$f" 2>/dev/null) || return 1
  mtime=$(stat -c %Y -- "$f" 2>/dev/null) || return 1
  h=$(sha256sum -- "$f" 2>/dev/null) || return 1
  h=${h%% *}
  [[ $h =~ ^[0-9a-f]{64}$ ]] || return 1
  printf 'PF_SIZE\t%s\nPF_MTIME\t%s\nPF_SHA\t%s\n' "$size" "$mtime" "$h"
}
efile_regular() { # resolves a relative path to a real regular non-symlink file inside the project
  local rel="$1" path
  [[ -n $rel && $rel != /* && $rel != *\\* && /$rel/ != */.git/* ]] || die "Invalid file path."
  path=$(inside "$rel") || exit 1
  [[ -f $path && ! -L $path && -r $path ]] || die "File is missing or not a regular file."
  printf '%s' "$path"
}
case $op in
diagnostics)
  printf 'PF_DIAG\t1\n'
  printf 'PF_TERMUX\t1\n'
  if [[ -d $dir && ! -L $dir ]]; then printf 'PF_WORKSPACE\t1\n'; else printf 'PF_WORKSPACE\t0\n'; fi
  if command -v proot-distro >/dev/null 2>&1; then printf 'PF_PROOT_DISTRO\t1\n'; else printf 'PF_PROOT_DISTRO\t0\n'; fi
  prefix="${PREFIX:-/data/data/com.termux/files/usr}"
  debdir="$prefix/var/lib/proot-distro/installed-rootfs/debian"
  if [[ -d $debdir && ! -L $debdir ]]; then printf 'PF_DEBIAN\t1\n'; else printf 'PF_DEBIAN\t0\n'; fi
  if [[ -d $debdir && ( -e $debdir/usr/local/bin/opencode || -e $debdir/usr/bin/opencode ) ]]; then
    printf 'PF_DEBIAN_OPENCODE\t1\n'
  else printf 'PF_DEBIAN_OPENCODE\t0\n'; fi
  sdk=0
  for d in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk" "$prefix/opt/android-sdk" "$HOME/android-sdk"; do
    if [[ -n $d && -d $d && ( -d $d/platforms || -d $d/build-tools ) ]]; then sdk=1; break; fi
  done
  printf 'PF_ANDROID_SDK\t%s\n' "$sdk"
  mem=""
  if [[ -r /proc/meminfo ]]; then
    mem=$(awk '/^MemAvailable:/{print $2; exit}' /proc/meminfo 2>/dev/null)
    [[ -n $mem ]] || mem=$(awk '/^MemFree:/{print $2; exit}' /proc/meminfo 2>/dev/null)
  fi
  [[ $mem =~ ^[0-9]+$ ]] && printf 'PF_MEM_AVAILABLE_KB\t%s\n' "$mem"
  storage=$(df -Pk "$HOME" 2>/dev/null | awk 'NR==2{print $4}')
  [[ $storage =~ ^[0-9]+$ ]] && printf 'PF_STORAGE_AVAILABLE_KB\t%s\n' "$storage"
  for tool in node npm npx pnpm yarn bun python python3 pip pip3 git java javac gradle cargo rustc go mvn make cmake gcc clang zip unzip proot-distro opencode apt apt-get pkg adb; do
    if command -v "$tool" >/dev/null 2>&1; then
      printf 'PF_TOOL\t%s\t1\t%s\n' "$tool" "$(diag_version_b64 "$tool")"
    else
      printf 'PF_TOOL\t%s\t0\t\n' "$tool"
    fi
  done
  if [[ -d $debdir && ! -L $debdir ]]; then
    for entry in node:usr/bin/node npm:usr/bin/npm python3:usr/bin/python3 git:usr/bin/git java:usr/bin/java apt:usr/bin/apt apt-get:usr/bin/apt-get dpkg:usr/bin/dpkg; do
      name=${entry%%:*}; rel=${entry#*:}
      if [[ -e $debdir/$rel ]]; then printf 'PF_DEBIAN_TOOL\t%s\t1\n' "$name"; else printf 'PF_DEBIAN_TOOL\t%s\t0\n' "$name"; fi
    done
  fi
  for f in package.json package-lock.json pnpm-lock.yaml yarn.lock bun.lock bun.lockb pyproject.toml requirements.txt setup.py settings.gradle settings.gradle.kts build.gradle build.gradle.kts gradlew Cargo.toml go.mod pom.xml Makefile index.html local.properties main.py; do
    if [[ -f $dir/$f && ! -L $dir/$f ]]; then printf 'PF_FILE\t%s\n' "$f"; fi
  done
  if [[ ( -d $dir/tests && ! -L $dir/tests ) || ( -d $dir/test && ! -L $dir/test ) ]]; then printf 'PF_FILE\ttests\n'; fi
  if [[ -d $dir && ! -L $dir ]] && find "$dir" -maxdepth 2 -type f \( -name 'test_*.py' -o -name '*_test.py' \) -print -quit 2>/dev/null | grep -q .; then printf 'PF_FILE\ttest_python\n'; fi
  if [[ -f $dir/gradlew && -x $dir/gradlew ]]; then printf 'PF_GRADLEW_EXEC\t1\n'; else printf 'PF_GRADLEW_EXEC\t0\n'; fi
  for pair in package.json:PF_PACKAGE_JSON_B64 build.gradle.kts:PF_GRADLE_BUILD_B64 build.gradle:PF_GRADLE_BUILD_B64 settings.gradle.kts:PF_GRADLE_SETTINGS_B64 settings.gradle:PF_GRADLE_SETTINGS_B64 Makefile:PF_MAKEFILE_B64; do
    f=${pair%%:*}; tag=${pair#*:}
    if [[ -f $dir/$f && ! -L $dir/$f ]]; then
      data=$(diag_b64_file "$dir/$f" 60000) || data=""
      [[ -n $data ]] && printf '%s\t%s\n' "$tag" "$data"
    fi
  done
  printf 'PF_DIAG_END\n' ;;
create)
  [[ -e $dir ]] && die "A folder with this name already exists."
  mkdir -p "$dir"
  if command -v git >/dev/null; then git -C "$dir" init -q && echo "Created with a Git repository."
  else echo "Created. Install git (pkg install git) to use version control."; fi ;;
clone)
  need git
  clean_https
  [[ -e $dir ]] && die "A folder with this name already exists."
  git_auth
  if git clone -q -- "$arg" "$dir"; then echo "Cloned."
  else rm -rf -- "$dir"; die "Clone failed. Check the address and, for private repositories, the saved GitHub token."; fi ;;
importzip)
  [[ -n ${PALMFORGE_INPUT:-} ]] || die "No archive received."
  need unzip
  archive="$state/$slug-import.zip"
  stage="$state/$slug-stage.$$"
  old="$state/$slug-old.$$"
  cleanup() { [[ -n ${stage:-} ]] && rm -rf -- "$stage"; [[ -n ${old:-} ]] && rm -rf -- "$old"; rm -f -- "$archive"; }
  trap cleanup EXIT
  ( umask 077; printf '%s' "$PALMFORGE_INPUT" | base64 -d > "$archive" ) || die "Could not read the archive."
  chmod 600 "$archive"
  # Validate the central directory listing first: only regular files/directories, bounded sizes,
  # bounded total expansion, bounded count and no suspicious compression ratio.
  if ! unzip -Z -l "$archive" 2>/dev/null | awk '
    BEGIN { count=0; total=0; bad=0 }
    $1 ~ /^[-dl][-rwxstST]+$/ && $2 ~ /^[0-9]+\.[0-9]+$/ {
      mode=$1; len=$4+0; comp=$6+0; count++; total+=len;
      if (mode !~ /^[-d]/) { bad=1; exit }
      if (len > 2097152) { bad=1; exit }
      if (total > 12000000) { bad=1; exit }
      if (len > 0 && comp <= 0) { bad=1; exit }
      if (len > 65536 && comp > 0 && len / comp > 100) { bad=1; exit }
    }
    END {
      if (bad || count == 0 || count > 2000 || total > 12000000) exit 2
    }' >/dev/null; then die "Unsafe or invalid archive."; fi
  # Validate every entry name: relative only, no traversal/control chars/.git/backslashes,
  # no duplicates (case-insensitive), bounded depth and segment length, and no file/dir conflicts.
  if ! unzip -Z1 "$archive" 2>/dev/null | awk '
    BEGIN { bad=0 }
    {
      name=$0
      if (name == "" || length(name) > 1024) { bad=1; exit }
      if (name ~ /[\001-\037\177]/ || index(name, "\\") > 0 || index(name, ":") > 0) { bad=1; exit }
      if (substr(name,1,1) == "/") { bad=1; exit }
      isdir = (substr(name, length(name), 1) == "/")
      if (isdir) name = substr(name, 1, length(name)-1)
      if (name == "") { bad=1; exit }
      n = split(name, parts, "/")
      if (n == 0 || n > 20) { bad=1; exit }
      for (i=1; i<=n; i++) {
        p=parts[i]
        if (p == "" || p == "." || p == ".." || length(p) > 255) { bad=1; exit }
        if (tolower(p) == ".git") { bad=1; exit }
      }
      key=tolower(name)
      if (key in files || key in dirs) { bad=1; exit }
      tmp=key
      while (match(tmp, /\/[^\/]*$/)) {
        tmp=substr(tmp,1,RSTART-1)
        if (tmp in files) { bad=1; exit }
      }
      if (isdir) {
        if (key in files) { bad=1; exit }
        for (k in files) if (index(k, key "/") == 1) { bad=1; exit }
        dirs[key]=1
      } else {
        for (k in dirs) if (index(k, key "/") == 1) { bad=1; exit }
        for (k in files) if (index(k, key "/") == 1) { bad=1; exit }
        files[key]=1
      }
    }
    END { if (bad) exit 2 }' >/dev/null; then die "Unsafe archive paths."; fi
  ( umask 077; mkdir -p "$stage" ) || die "Could not create a staging folder."
  chmod 700 "$stage"
  if ! unzip -qq "$archive" -d "$stage" >/dev/null 2>&1; then die "Could not unpack the archive."; fi
  # Verify extracted tree: regular files/directories only, inside the staging directory, bounded.
  if [[ -n $(find "$stage" -mindepth 1 ! -type f ! -type d -print -quit 2>/dev/null) ]]; then die "Archive contains symlinks or special files."; fi
  base=$(realpath "$stage") || die "Could not resolve staging folder."
  if [[ -n $(find "$stage" -type f -exec realpath {} + 2>/dev/null | awk -v b="$base" 'index($0, b "/") != 1 { print; exit }') ]]; then die "Archive extracted outside the staging folder."; fi
  file_count=$(find "$stage" -type f 2>/dev/null | wc -l | tr -d ' ')
  total_size=$(find "$stage" -type f -exec stat -c %s {} + 2>/dev/null | awk '{s+=$1} END {print s+0}')
  [[ $file_count -ge 1 && $file_count -le 2000 && $total_size -le 12000000 ]] || die "Archive contains no files or exceeds limits."
  # Promote into the workspace: refuse to overwrite a non-empty folder unless the caller
  # explicitly passed "replace" (after user authorization); swap atomically and keep .git.
  if [[ -e $dir ]]; then
    if [[ -n $(find "$dir" -mindepth 1 -maxdepth 1 -print -quit 2>/dev/null) ]]; then
      [[ $arg == replace ]] || die "Project folder already has files. Explicit overwrite authorization is required."
      if [[ -e $dir/.git && ! -e $stage/.git ]]; then mv -- "$dir/.git" "$stage/.git" || die "Could not preserve .git."; fi
      mv -- "$dir" "$old" || die "Could not stage the existing project folder."
      if ! mv -- "$stage" "$dir"; then mv -- "$old" "$dir" 2>/dev/null; die "Could not activate the imported folder."; fi
      stage=""
      rm -rf -- "$old"
      old=""
    else
      rmdir -- "$dir" || die "Could not replace the empty project folder."
      mv -- "$stage" "$dir" || die "Could not activate the imported folder."
      stage=""
    fi
  else
    mv -- "$stage" "$dir" || die "Could not activate the imported folder."
    stage=""
  fi
  rm -f -- "$archive"
  count=$(find "$dir" -type f 2>/dev/null | wc -l | tr -d ' ')
  echo "Imported into ~/projects/$slug ($count files)." ;;
template)
  entered
  case $arg in
    blank)
      [[ -e README.md ]] || printf '# %s\n' "$slug" > README.md ;;
    node)
      [[ -e package.json ]] || cat > package.json <<'EOF'
{
  "name": "app",
  "version": "0.1.0",
  "private": true,
  "scripts": { "start": "node index.js", "test": "node --test" }
}
EOF
      [[ -e index.js ]] || cat > index.js <<'EOF'
console.log("Hello from PalmForge");
EOF
      [[ -e README.md ]] || printf '# %s\n\nNode.js project. Run with: npm start\n' "$slug" > README.md ;;
    web)
      [[ -e index.html ]] || cat > index.html <<'EOF'
<!doctype html>
<html lang="en">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>App</title><link rel="stylesheet" href="styles.css"></head>
<body><h1>Hello from PalmForge</h1><script src="app.js"></script></body>
</html>
EOF
      [[ -e styles.css ]] || printf 'body { font-family: system-ui, sans-serif; margin: 2rem; }\n' > styles.css
      [[ -e app.js ]] || printf 'console.log("ready");\n' > app.js
      [[ -e README.md ]] || printf '# %s\n\nStatic web project. Open index.html in a browser.\n' "$slug" > README.md ;;
    python)
      [[ -e main.py ]] || cat > main.py <<'EOF'
def main():
    print("Hello from PalmForge")


if __name__ == "__main__":
    main()
EOF
      [[ -e requirements.txt ]] || : > requirements.txt
      [[ -e README.md ]] || printf '# %s\n\nPython project. Run with: python main.py\n' "$slug" > README.md ;;
    *) die "Unknown template." ;;
  esac
  echo "Added the $arg template. Existing files were kept." ;;
list)
  path=$(inside "$arg") || exit 1
  cd "$path" || die "Not a folder."
  shopt -s nullglob dotglob
  for f in *; do [[ $f == .git ]] && continue; if [[ -d $f ]]; then printf 'd\t%s\n' "$f"; else printf 'f\t%s\n' "$f"; fi; done ;;
read)
  path=$(inside "$arg") || exit 1
  [[ -f $path ]] || die "Not a file."
  if [[ -s $path ]] && ! grep -qI . "$path"; then die "This is a binary file."; fi
  head -c 40000 "$path" ;;
# ---- Code editor file operations. Raw bytes travel as base64 on stdout/stdin; never in argv. ----
# Limits match the app: 512 KB per editable file. Paths are resolved and confined inside the project.
efile-stat)
  path=$(efile_regular "$arg") || exit 1
  printf 'PF_EDITOR_STAT\n'
  efile_meta "$path" || die "Could not read file metadata." ;;
efile-read)
  path=$(efile_regular "$arg") || exit 1
  size=$(stat -c %s -- "$path" 2>/dev/null) || die "Could not read file size."
  if (( size > 524288 )); then die "The file is larger than 512 KB and cannot be opened safely in the editor."; fi
  printf 'PF_EDITOR_FILE\n'
  efile_meta "$path" || die "Could not read file metadata."
  printf 'PF_B64\t'
  base64 < "$path" 2>/dev/null | tr -d '\r\n'
  printf '\n' ;;
efile-write) # ARG: path, expected sha (or -), mode (create|update|overwrite); stdin: base64 bytes
  [[ $arg == *$'\n'* ]] || die "Invalid editor save request."
  rel=${arg%%$'\n'*}; rest=${arg#*$'\n'}
  expected=${rest%%$'\n'*}; wmode=${rest#*$'\n'}
  [[ $arg == *$'\n'*$'\n'* && -n $rel ]] || die "Invalid editor save request."
  [[ $wmode == create || $wmode == update || $wmode == overwrite ]] || die "Invalid save mode."
  [[ -n $rel && $rel != /* && $rel != *\\* && /$rel/ != */.git/* ]] || die "Invalid file path."
  parent=$(inside "$(dirname -- "$rel")") || exit 1
  name=$(basename -- "$rel")
  [[ $name != . && $name != .. && -n $name && $name != */* ]] || die "Invalid file name."
  target="$parent/$name"
  [[ ! -L $target && ! -d $target ]] || die "That path cannot be written."
  if [[ $wmode == create ]]; then
    [[ ! -e $target ]] || die "A file with this path already exists."
  elif [[ $wmode == update || $wmode == overwrite ]]; then
    [[ -f $target && ! -L $target ]] || die "File no longer exists in the project."
    if [[ $wmode == update ]]; then
      cur=$(sha256sum -- "$target" 2>/dev/null) || die "Could not read the file on disk."
      cur=${cur%% *}
      [[ $expected =~ ^[0-9a-f]{64}$ && $cur == "$expected" ]] || die "CONFLICT: the file changed on disk since it was opened."
    fi
  fi
  # Move the base64 payload to a non-exported shell variable. Keeping it in the environment would
  # exceed the per-string exec limit for large files when mktemp/base64/chmod run.
  efile_payload=${PALMFORGE_INPUT:-}
  unset PALMFORGE_INPUT
  tmp=$(mktemp "$parent/.palmforge-edit.XXXXXX" 2>/dev/null) || die "Could not create a temporary file. The folder may be read-only."
  trap 'rm -f -- "$tmp" 2>/dev/null || true' EXIT
  if ! printf '%s' "$efile_payload" | base64 -d > "$tmp" 2>/dev/null; then die "Could not decode the file content."; fi
  unset efile_payload
  size=$(wc -c < "$tmp" 2>/dev/null | tr -d ' ') || die "Could not write the temporary file."
  if [[ ! $size =~ ^[0-9]+$ ]] || (( size > 524288 )); then die "The file is larger than 512 KB and cannot be saved safely."; fi
  if [[ -f $target ]]; then chmod "$(stat -c %a -- "$target" 2>/dev/null || echo 600)" "$tmp" 2>/dev/null || true; else chmod 600 "$tmp" 2>/dev/null || true; fi
  mv -f -- "$tmp" "$target" || die "Could not save the file. The folder may be read-only."
  trap - EXIT
  printf 'SAVED\n'
  efile_meta "$target" || die "The file was saved but its new metadata could not be read." ;;
efile-rename) # ARG: old path, newline, new path
  [[ $arg == *$'\n'* ]] || die "Invalid rename request."
  oldrel=${arg%%$'\n'*}; newrel=${arg#*$'\n'}
  [[ -n $oldrel && -n $newrel && $oldrel != *$'\n'* ]] || die "Invalid rename request."
  oldpath=$(efile_regular "$oldrel") || exit 1
  [[ -n $newrel && $newrel != /* && $newrel != *\\* && /$newrel/ != */.git/* ]] || die "Invalid new file path."
  newparent=$(inside "$(dirname -- "$newrel")") || exit 1
  newname=$(basename -- "$newrel")
  [[ $newname != . && $newname != .. && -n $newname && $newname != */* ]] || die "Invalid new file name."
  newpath="$newparent/$newname"
  [[ ! -e $newpath && ! -L $newpath ]] || die "A file with this path already exists."
  mv -- "$oldpath" "$newpath" || die "Could not rename the file."
  printf 'RENAMED\n'
  efile_meta "$newpath" || die "The file was renamed but its metadata could not be read." ;;
status) repo; git status --short --branch ;;
diff) repo
  git status --short
  git diff --stat
  git diff | head -c 40000
  git diff --cached | head -c 20000 ;;
log) repo; git log --oneline --decorate -n 30 2>/dev/null || echo "No commits yet." ;;
commit) repo
  [[ -n $arg ]] || die "Enter a commit message."
  git config user.name >/dev/null || { git config user.name PalmForge; echo "Set a local Git name: PalmForge"; }
  git config user.email >/dev/null || git config user.email palmforge@localhost
  git add -A && git commit -m "$arg" ;;
write) entered # ARG is the path, a newline, then the content
  path=${arg%%$'\n'*}; body=${arg#*$'\n'}
  [[ $arg == *$'\n'* && -n $path ]] || die "Enter a file name."
  parent=$(inside "$(dirname -- "$path")") || exit 1
  name=$(basename -- "$path"); target="$parent/$name"
  [[ /$path/ != */.git/* && $name != . && $name != .. && ! -L $target && ! -d $target ]] || die "That path cannot be written."
  [[ ! -f $target || $(wc -c <"$target") -lt 40000 ]] || die "This file is too large to edit here."
  if [[ -n $body ]]; then printf '%s\n' "$body" >"$target"; else : >"$target"; fi && echo "Saved." ;;
remove) entered
  [[ /$arg/ != */.git/* && ! -L $dir/$arg ]] || die "That path cannot be deleted."
  path=$(inside "$arg") || exit 1
  [[ -f $path ]] || die "Not a file."
  rm -- "$path" && echo "Deleted $arg." ;;
branches) repo; git branch -a ;;
switch|branch) repo
  git check-ref-format --branch "$arg" >/dev/null 2>&1 && [[ $arg != -* ]] || die "Invalid branch name."
  if [[ $op == branch ]]; then git switch -c "$arg"; else git switch "$arg"; fi ;;
remote) repo
  clean_https
  if git remote get-url origin >/dev/null 2>&1; then git remote set-url origin "$arg"; else git remote add origin "$arg"; fi && echo "Remote origin set." ;;
pull) repo; git_auth; git pull --ff-only ;;
push) repo; git_auth; git push -u origin HEAD ;;
run) entered
  [[ -n $arg ]] || die "Enter a command."
  timeout 600 bash -c "$arg" 2>&1 </dev/null &
  pid=$!; echo "$pid" > "$state/$slug.pid"
  wait "$pid"; code=$?
  rm -f "$state/$slug.pid"
  [[ $code == 124 ]] && echo "Stopped after 10 minutes."
  exit $code ;;
run-debian) entered
  [[ -n $arg ]] || die "Enter a command."
  need proot-distro
  prefix="${PREFIX:-/data/data/com.termux/files/usr}"
  debdir="$prefix/var/lib/proot-distro/installed-rootfs/debian"
  [[ -d $debdir && ! -L $debdir ]] || die "Debian PRoot is not installed. Nothing was installed automatically."
  timeout 600 proot-distro login debian --bind "$root:/root/projects" -- bash -c 'cd "/root/projects/$1" || exit 1; shift; exec bash -c "$1"' _ "$slug" "$arg" 2>&1 </dev/null &
  pid=$!; echo "$pid" > "$state/$slug.pid"
  wait "$pid"; code=$?
  rm -f "$state/$slug.pid"
  [[ $code == 124 ]] && echo "Stopped after 10 minutes."
  exit $code ;;
cancel)
  [[ -f $state/$slug.pid ]] || die "Nothing is running."
  kill -TERM "$(cat "$state/$slug.pid")" 2>/dev/null; echo "Cancel requested." ;;
tools)
  for tool in node npm python python3 pip git java gradle zip unzip; do
    if command -v "$tool" >/dev/null 2>&1; then
      v=$("$tool" --version 2>&1 | head -n 1 | cut -c1-60)
      printf '%s\t%s\n' "$tool" "${v:-installed}"
    else
      printf '%s\tnot installed\n' "$tool"
    fi
  done ;;
manifest) entered
  find . -path ./.git -prune -o -type f -print 2>/dev/null | sort | while IFS= read -r f; do
    stat -c '%n	%s	%Y' "$f" 2>/dev/null
  done | sed 's|^\./||' | head -c 60000 ;;
export)
  need zip; entered
  out="$HOME/storage/downloads"
  [[ -d $out ]] || die "Run termux-setup-storage in Termux once, then export again."
  name="$slug-$(date +%Y%m%d-%H%M%S).zip"
  cd "$root" && zip -qry "$out/$name" "$slug" -x "*/node_modules/*" && echo "Saved to Downloads/$name" ;;
tm-list)
  printf 'TM_LIST\n'
  if [[ -d $tm_snaproot ]]; then
    for d in "$tm_snaproot"/s-*; do
      [[ -d $d && ! -L $d ]] || continue
      id=${d##*/}
      tm_valid_id "$id" || continue
      tm_load_snapshot "$d" "$id" || continue
      [[ -f $d/snapshot.zip && ! -L $d/snapshot.zip && -f $d/files.tsv && ! -L $d/files.tsv && -f $d/complete && ! -L $d/complete ]] || continue
      name=$(tm_clean_text "$TM_NAME")
      desc=$(tm_clean_text "$TM_DESC")
      stored=0
      for f in "$d"/*; do
        [[ -f $f && ! -L $f ]] || continue
        b=$(stat -c %s -- "$f" 2>/dev/null) || continue
        stored=$((stored + b))
      done
      printf 'SNAP\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$TM_ID" "$TM_CREATED" "$TM_FILES" "$TM_TOTAL" "$TM_ARCHIVE_BYTES" "$name" "$desc" "$TM_ARCHIVE_SHA" "$TM_MANIFEST_SHA" "$stored"
    done
  fi
  printf 'TM_LIST_END\n' ;;
tm-create)
  created_id=$(tm_create_internal "${arg:-}") || exit 1
  printf 'CREATED\t%s\n' "$created_id" ;;
tm-delete)
  [[ -n ${arg:-} ]] || die "Invalid snapshot identifier."
  tm_valid_id "$arg" || die "Invalid snapshot identifier."
  target="$tm_snaproot/$arg"
  [[ -d $target && ! -L $target ]] || die "Snapshot not found."
  tm_load_snapshot "$target" "$arg" || die "Snapshot is incomplete and cannot be deleted here."
  rm -rf -- "$target" || die "Could not delete the snapshot."
  printf 'DELETED\t%s\n' "$arg" ;;
tm-compare)
  a_id=${arg%% *}; b_id=${arg#* }
  [[ $arg == *" "* ]] || die "Choose two snapshots to compare."
  tm_valid_id "$a_id" && tm_valid_id "$b_id" || die "Invalid snapshot identifier."
  [[ $a_id != "$b_id" ]] || die "Choose two different snapshots."
  da="$tm_snaproot/$a_id"; db="$tm_snaproot/$b_id"
  tm_load_snapshot "$da" "$a_id" || die "Snapshot not found or incomplete."
  if ! tm_verify_snapshot "$da" "$a_id"; then die "Snapshot $a_id failed integrity validation: $TM_ERR"; fi
  tm_load_snapshot "$db" "$b_id" || die "Snapshot not found or incomplete."
  if ! tm_verify_snapshot "$db" "$b_id"; then die "Snapshot $b_id failed integrity validation: $TM_ERR"; fi
  printf 'TM_DIFF\n'
  awk -F '\t' '
    NR==FNR { a[$2]=$1; next }
    { b[$2]=$1 }
    END {
      for (k in a) if (!(k in b)) print "REM\t" k
      for (k in b) {
        if (!(k in a)) print "ADD\t" k
        else if (a[k] != b[k]) print "MOD\t" k
      }
    }
  ' "$da/files.tsv" "$db/files.tsv"
  printf 'TM_DIFF_END\n' ;;
tm-preview)
  tm_preview_internal "${arg:-}" || exit 1 ;;
tm-restore)
  [[ -n ${arg:-} ]] || die "Invalid snapshot identifier."
  tm_valid_id "$arg" || die "Invalid snapshot identifier."
  [[ -d $dir && ! -L $dir ]] || die "Restore aborted: project folder is missing. The project was not changed."
  tm_load_snapshot "$tm_snaproot/$arg" "$arg" || die "Restore aborted: snapshot not found or incomplete. The project was not changed."
  if ! tm_verify_snapshot "$tm_snaproot/$arg" "$arg"; then
    die "Restore aborted: snapshot failed validation. The project was not changed. ($TM_ERR)"
  fi
  tm_load_snapshot "$tm_snaproot/$arg" "$arg" || die "Restore aborted: snapshot became unavailable. The project was not changed."
  dir_mode=$(stat -c %a -- "$dir" 2>/dev/null) || die "Restore aborted: could not read the project folder."
  stage=$(mktemp -d "$state/.tm-stage.XXXXXX" 2>/dev/null) || die "Restore aborted: could not create a staging folder. The project was not changed."
  chmod 700 "$stage" 2>/dev/null || true
  TM_RESTORE_STAGE="$stage"; TM_RESTORE_OLD=""; TM_RESTORE_OLD_DISPOSABLE=0
  trap tm_restore_cleanup EXIT
  if (( TM_FILES > 0 )); then
    if ! ( cd "$stage" && unzip -qq "$tm_snaproot/$arg/snapshot.zip" -d "$stage" ) >/dev/null 2>&1; then
      die "Restore aborted: could not unpack the snapshot. The project was not changed."
    fi
  fi
  if ! tm_verify_extracted "$tm_snaproot/$arg" "$stage"; then
    die "Restore aborted: extracted files failed integrity verification. The project was not changed. ($TM_ERR)"
  fi
  case $dir_mode in
    [0-7][0-7][0-7]|[0-7][0-7][0-7][0-7]) chmod "$dir_mode" "$stage" 2>/dev/null || true ;;
  esac
  # The target snapshot is fully validated before a safety checkpoint consumes storage or a slot.
  safety_id=$(tm_create_internal "Safety checkpoint before restoring $arg") || die "Restore aborted: could not create a safety checkpoint. The project was not changed."

  old="$state/.tm-old.$arg.$$.$RANDOM"
  while [[ -e $old || -L $old ]]; do old="$state/.tm-old.$arg.$$.$RANDOM"; done
  TM_RESTORE_OLD="$old"
  if ! mv -- "$dir" "$old"; then
    die "Restore aborted: could not move the current project folder. The project was not changed."
  fi
  if ! tm_move_preserved "$old" "$stage"; then
    tm_rollback_restore "$old" "$stage" || true
    die "Restore failed while preserving .git or generated folders. The current project was kept."
  fi
  if ! mv -- "$stage" "$dir"; then
    tm_rollback_restore "$old" "$stage" || true
    die "Restore failed to activate the restored files. The current project was restored."
  fi
  TM_RESTORE_STAGE=""
  TM_RESTORE_OLD_DISPOSABLE=1
  rm -rf -- "$old" 2>/dev/null || true
  TM_RESTORE_OLD=""; TM_RESTORE_OLD_DISPOSABLE=0
  trap - EXIT
  printf 'RESTORED\t%s\t%s\n' "$arg" "$safety_id" ;;
delete)
  rm -rf -- "$dir" || die "Could not delete the project folder."
  rm -rf -- "$state/snapshots/$slug" || die "The project folder was deleted, but its snapshots could not be removed."
  echo "Deleted." ;;
*) die "Unknown operation." ;;
esac
