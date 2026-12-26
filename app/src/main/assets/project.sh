# PalmForge project operations: bash -c "$(this file)" palmforge OP SLUG [ARG]
# Arguments arrive as positional parameters and are never pasted into the script.
# PALMFORGE_INPUT (one line on stdin) carries a Git token or an imported ZIP; it is never in argv.
set -u
op=${1:-}; slug=${2:-}; arg=${3:-}
die() { echo "$*" >&2; exit 1; }
need() { command -v "$1" >/dev/null || die "$1 is not installed. Run in Termux: pkg install $1"; }
[[ $slug =~ ^[a-z0-9][a-z0-9-]*$ && $slug != default ]] || die "Invalid project folder name."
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

case $op in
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
delete)
  rm -rf -- "$dir" && echo "Deleted." ;;
*) die "Unknown operation." ;;
esac
