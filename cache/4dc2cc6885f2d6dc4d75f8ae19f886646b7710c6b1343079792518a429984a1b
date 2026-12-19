#!/usr/bin/env bash
#
# install.sh — Aidevix CLI'ni o'rnatish skripti.
#
# Nima qiladi:
#   1. Kerakli vositalarni (fzf) tekshiradi.
#   2. Foydalanuvchi shell konfiguratsiyasini (platforma/shell'ga mos: macOS bash ->
#      ~/.bash_profile, Linux bash -> ~/.bashrc, zsh -> ~/.zshrc, fish ->
#      ~/.config/fish/conf.d/aidevix.fish, boshqa -> ~/.profile) ZAXIRALAYDI.
#   3. `aidevix` buyrug'ini ~/.local/bin'ga symlink qilib joylaydi.
#   4. ~/.local/bin'ni PATH'ga qo'shadi (kerak bo'lsa).
#   5. Agentlar konfiguratsiyasini ~/.config/ai-cli'ga ko'chiradi.
#
# Xavfsizlik tamoyillari:
#   • set -Eeuo pipefail — har qanday xatoda darhol to'xtaydi.
#   • sudo TALAB QILMAYDI; faqat $HOME ichida ishlaydi.
#   • rc fayllarni o'zgartirishdan OLDIN zaxira oladi.
#   • Idempotent — qayta ishga tushirsa ham buzilmaydi.
#
# Exit kodlari: 0 — muvaffaqiyat, 1 — umumiy xato, 127 — kerakli vosita yo'q.

set -Eeuo pipefail

INSTALL_DIR="$(cd -P "$(dirname "${BASH_SOURCE[0]}")" >/dev/null 2>&1 && pwd)"

if [[ -r "$INSTALL_DIR/lib/common.sh" ]]; then
  # shellcheck source=lib/common.sh
  source "$INSTALL_DIR/lib/common.sh"
else
  log_info()    { printf '[i] %s\n' "$*" >&2; }
  log_warn()    { printf '[!] %s\n' "$*" >&2; }
  log_error()   { printf '[x] %s\n' "$*" >&2; }
  log_success() { printf '[✓] %s\n' "$*" >&2; }
  die() { local c="$1"; shift; log_error "$*"; exit "$c"; }
  # shellcheck disable=SC2059  # $f — ataylab format-satr
  t() { local f="$1"; shift; if (( $# )); then printf "$f" "$@"; else printf '%s' "$f"; fi; }
fi

on_install_error() {
  local line="$1"
  declare -f show_cursor >/dev/null 2>&1 && show_cursor
  if declare -f panel >/dev/null 2>&1; then
    panel "$(t "❌ O'rnatishda kutilmagan xatolik")" \
      "$(t "O'rnatish %s-qatorda to'xtadi." "$line")" \
      "" \
      "$(t "Quyidagilarni tekshiring:")" \
      "$(t "  • 🌐 Internet ulanishi bormi?")" \
      "$(t "  • 📁 \$HOME papkangizga yozish ruxsati bormi?")" \
      "$(t "  • 🧩 \"git\", \"curl\", \"fzf\" o'rnatilganmi? (\"aidevix --doctor\")")" \
      "" \
      "$(t "Muammo davom etsa, yuqoridagi xato matnini nusxalab yordam so'rang.")"
  fi
  exit 1
}
trap 'on_install_error "$LINENO"' ERR

readonly BIN_SRC="$INSTALL_DIR/bin/ai-selector.sh"
readonly CONFIG_SRC="$INSTALL_DIR/config/agents.conf"
readonly COMPLETION_SRC="$INSTALL_DIR/completions/aidevix.bash"
readonly FISH_COMPLETION_SRC="$INSTALL_DIR/completions/aidevix.fish"
readonly USER_CONFIG_DIR="$HOME/.config/ai-cli"
readonly USER_CONFIG="$USER_CONFIG_DIR/agents.conf"
readonly BIN_DIR="$HOME/.local/bin"
readonly CMD_NAME="aidevix"
readonly CMD_LINK="$BIN_DIR/$CMD_NAME"
readonly MARK_BEGIN="# >>> ai-cli (boshlanish) >>>"
readonly MARK_END="# <<< ai-cli (oxir) <<<"

# --- fzf'ni avtomatik o'rnatish (chiroyli menyu UI uchun) -----------------
# fzf MAJBURIY emas, lekin u bilan menyu ancha chiroyli (izlanadigan, preview'li).
# Bu yerda fzf'ni paket-menejersiz, to'g'ridan-to'g'ri GitHub releases'dan
# ~/.local/bin'ga yuklab olamiz — sudo TALAB QILMAYDI. Muvaffaqiyatsiz bo'lsa
# paket-menejer bilan urinamiz; u ham bo'lmasa — shunchaki ogohlantiramiz
# (o'rnatish TO'XTAMAYDI, chunki raqamli menyu baribir ishlaydi).
readonly FZF_FALLBACK_TAG="v0.73.1"

# Platforma (os) va arxitekturani fzf release nomlariga moslab aniqlaydi.
detect_os_arch() {
  local os="" arch="" s m
  s="$(uname -s 2>/dev/null || echo unknown)"
  m="$(uname -m 2>/dev/null || echo unknown)"
  case "$s" in
    Linux*)               os="linux" ;;
    Darwin*)              os="darwin" ;;
    MINGW*|MSYS*|CYGWIN*) os="windows" ;;
  esac
  case "$m" in
    x86_64|amd64)  arch="amd64" ;;
    arm64|aarch64) arch="arm64" ;;
    armv7l)        arch="armv7" ;;
  esac
  printf '%s %s\n' "$os" "$arch"
}

# GitHub API'dan eng so'nggi fzf tegini oladi; bo'lmasa — fallback teg.
fzf_latest_tag() {
  local tag=""
  if command -v curl >/dev/null 2>&1; then
    tag="$(curl -fsSL https://api.github.com/repos/junegunn/fzf/releases/latest 2>/dev/null \
           | grep -m1 '"tag_name"' | sed -E 's/.*"tag_name": *"([^"]+)".*/\1/' || true)"
  elif command -v wget >/dev/null 2>&1; then
    tag="$(wget -qO- https://api.github.com/repos/junegunn/fzf/releases/latest 2>/dev/null \
           | grep -m1 '"tag_name"' | sed -E 's/.*"tag_name": *"([^"]+)".*/\1/' || true)"
  fi
  [[ -n "$tag" ]] || tag="$FZF_FALLBACK_TAG"
  printf '%s\n' "$tag"
}

download_to() {
  local url="$1" out="$2"
  # Windows/Git Bash'da curl (schannel) ba'zan sertifikat-otzыv serveriga
  # ulana olmay "CRYPT_E_NO_REVOCATION_CHECK" xatosini beradi — shu tekshiruvni
  # o'tkazib yuborish uchun MINGW'da --ssl-no-revoke qo'shamiz.
  local norevoke=()
  case "$(uname -s 2>/dev/null)" in MINGW*|MSYS*|CYGWIN*) norevoke=(--ssl-no-revoke) ;; esac
  if command -v curl >/dev/null 2>&1; then
    curl ${norevoke[@]+"${norevoke[@]}"} -fsSL "$url" -o "$out"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "$out" "$url"
  else
    return 1
  fi
}

# fzf binarini GitHub releases'dan ~/.local/bin'ga yuklab oladi. 0 — muvaffaqiyat.
install_fzf_binary() {
  local os arch tag ver ext url tmp
  read -r os arch < <(detect_os_arch)
  [[ -n "$os" && -n "$arch" ]] || { log_warn "$(t "fzf: platforma aniqlanmadi (%s)." "$(uname -sm 2>/dev/null)")"; return 1; }

  tag="$(fzf_latest_tag)"; ver="${tag#v}"
  if [[ "$os" == "windows" ]]; then ext="zip"; else ext="tar.gz"; fi
  url="https://github.com/junegunn/fzf/releases/download/${tag}/fzf-${ver}-${os}_${arch}.${ext}"

  mkdir -p "$BIN_DIR"
  tmp="$(mktemp -d)"
  log_info "$(t "fzf yuklab olinmoqda: %s (%s)" "$tag" "${os}_${arch}")"
  if ! download_to "$url" "$tmp/fzf.$ext"; then
    rm -rf "$tmp"; log_warn "$(t "fzf yuklab bo'lmadi: %s" "$url")"; return 1
  fi

  if [[ "$ext" == "tar.gz" ]]; then
    if ! tar -xzf "$tmp/fzf.$ext" -C "$tmp" fzf 2>/dev/null; then
      rm -rf "$tmp"; log_warn "$(t "fzf arxivdan chiqarib bo'lmadi.")"; return 1
    fi
    mv -f "$tmp/fzf" "$BIN_DIR/fzf" && chmod +x "$BIN_DIR/fzf"
  else
    # Windows zip — unzip yoki Windows tar.exe (bsdtar) bilan ochamiz.
    if command -v unzip >/dev/null 2>&1; then
      unzip -o -q "$tmp/fzf.$ext" -d "$tmp" 2>/dev/null || true
    elif [[ -x /c/Windows/System32/tar.exe ]]; then
      ( cd "$tmp" && /c/Windows/System32/tar.exe -xf "fzf.$ext" ) 2>/dev/null || true
    else
      tar -xf "$tmp/fzf.$ext" -C "$tmp" 2>/dev/null || true
    fi
    if [[ -f "$tmp/fzf.exe" ]]; then
      mv -f "$tmp/fzf.exe" "$BIN_DIR/fzf.exe"
    else
      rm -rf "$tmp"; log_warn "$(t "fzf arxivdan chiqarib bo'lmadi (unzip kerak bo'lishi mumkin).")"; return 1
    fi
  fi
  rm -rf "$tmp"
  hash -r 2>/dev/null || true
  return 0
}

# fzf bor-yo'qligini tekshirib, bo'lmasa avtomatik o'rnatadi. Hech qachon
# o'rnatishni to'xtatmaydi (har doim 0 qaytaradi).
_ensure_fzf() {
  if command -v fzf >/dev/null 2>&1; then
    log_success "$(t "fzf topildi: %s" "$(command -v fzf)")"
    return 0
  fi
  # ~/.local/bin hali PATH'da bo'lmasligi mumkin (yangi o'rnatilgan fzf) — qayta yuklamaymiz.
  local f
  for f in "$BIN_DIR/fzf" "$BIN_DIR/fzf.exe"; do
    if [[ -x "$f" ]]; then log_success "$(t "fzf topildi: %s" "$f")"; return 0; fi
  done

  log_info "$(t "fzf topilmadi — chiroyli menyu uchun avtomatik o'rnatamiz...")"

  # 1) To'g'ridan-to'g'ri binar (sudo talab qilmaydi, eng universal).
  if install_fzf_binary && { command -v fzf >/dev/null 2>&1 || [[ -x "$BIN_DIR/fzf" || -x "$BIN_DIR/fzf.exe" ]]; }; then
    log_success "$(t "fzf o'rnatildi: %s" "$BIN_DIR")"
    return 0
  fi

  # 2) Paket-menejer bilan urinib ko'ramiz.
  if command -v brew >/dev/null 2>&1; then
    log_info "$(t "fzf brew orqali o'rnatilmoqda...")"
    brew install fzf >/dev/null 2>&1 && command -v fzf >/dev/null 2>&1 && { log_success "$(t "fzf o'rnatildi (brew).")"; return 0; }
  fi
  if command -v winget >/dev/null 2>&1; then
    log_info "$(t "fzf winget orqali o'rnatilmoqda...")"
    winget install --id=junegunn.fzf -e --accept-source-agreements --accept-package-agreements >/dev/null 2>&1 \
      && { log_success "$(t "fzf o'rnatildi (winget). Terminalni qayta oching.")"; return 0; }
  fi

  # 3) Hammasi muvaffaqiyatsiz — ogohlantiramiz (xato emas).
  if declare -f panel >/dev/null 2>&1; then
    panel "$(t "ℹ️  fzf avtomatik o'rnatilmadi — muammo emas")" \
      "$(t "Chiroyli, izlanadigan menyu uchun fzf tavsiya etiladi, lekin u bo'lmasa")" \
      "$(t "ham \"aidevix\" oddiy raqamli menyu bilan bemalol ishlayveradi.")" \
      "" \
      "$(t "👉 Keyinroq qo'lda o'rnatishingiz mumkin: %s" "$(tool_hint fzf)")"
  else
    log_warn "$(t "fzf avtomatik o'rnatilmadi (ixtiyoriy). Qo'lda: %s" "$(tool_hint fzf 2>/dev/null || echo 'https://github.com/junegunn/fzf')")"
  fi
  return 0
}

# set -e ostida ichki buyruqlar xatosi o'rnatishni to'xtatmasligi uchun
# ERR tutqichini vaqtincha o'chirib chaqiramiz (fzf — ixtiyoriy bosqich).
ensure_fzf() {
  trap - ERR
  set +e
  _ensure_fzf
  set -Eeuo pipefail
  trap 'on_install_error "$LINENO"' ERR
}

# --- 1) Kerakli vositalar -------------------------------------------------
check_prerequisites() {
  log_info "$(t "Kerakli vositalar tekshirilmoqda...")"
  [[ -r "$BIN_SRC" ]]    || die 1 "$(t "Asosiy skript topilmadi: %s" "$BIN_SRC")"
  [[ -r "$CONFIG_SRC" ]] || die 1 "$(t "Konfiguratsiya topilmadi: %s" "$CONFIG_SRC")"

  # fzf'ni avtomatik o'rnatamiz (chiroyli menyu UI uchun). Ixtiyoriy bosqich —
  # muvaffaqiyatsiz bo'lsa ham o'rnatish davom etadi (raqamli menyu ishlaydi).
  ensure_fzf
}

# detect_os — "darwin" | "linux" | "windows" | "other". AIDEVIX_FORCE_OS bilan
# majburlanadi (testlar uchun).
detect_os() {
  local s="${AIDEVIX_FORCE_OS:-}"
  [[ -n "$s" ]] || s="$(uname -s 2>/dev/null || echo unknown)"
  case "$s" in
    darwin|Darwin*)                  printf 'darwin\n' ;;
    linux|Linux*)                    printf 'linux\n' ;;
    windows|MINGW*|MSYS*|CYGWIN*)    printf 'windows\n' ;;
    *)                               printf 'other\n' ;;
  esac
}

# detect_shell_kind — foydalanuvchi login shell'i: "zsh" | "bash" | "fish" | "other".
detect_shell_kind() {
  local n; n="$(basename "${SHELL:-/bin/bash}")"
  case "$n" in
    zsh)  printf 'zsh\n' ;;
    bash) printf 'bash\n' ;;
    fish) printf 'fish\n' ;;
    *)    printf 'other\n' ;;
  esac
}

# fish_snippet_path — fish uchun conf.d fayli (har sessiyada avtomatik o'qiladi).
fish_snippet_path() { printf '%s\n' "${XDG_CONFIG_HOME:-$HOME/.config}/fish/conf.d/aidevix.fish"; }

# detect_shell_rc — PATH bloki yoziladigan fayl. Platforma + shell bo'yicha:
#   zsh              -> ${ZDOTDIR:-~}/.zshrc
#   bash (macOS)     -> ~/.bash_profile (Terminal.app bash'ni LOGIN shell sifatida
#                       ochadi va faqat shuni o'qiydi, ~/.bashrc'ni EMAS). Fayl yo'q
#                       bo'lsa-yu ~/.bash_login yoki ~/.profile bor bo'lsa — bash
#                       aynan shuni o'qiydi, shuning uchun .bash_profile yaratib
#                       ularni "soyalab" qo'ymaymiz.
#   bash (Linux/Win) -> ~/.bashrc
#   fish             -> ~/.config/fish/conf.d/aidevix.fish
#   boshqa           -> ~/.profile
detect_shell_rc() {
  local kind os; kind="$(detect_shell_kind)"; os="$(detect_os)"
  case "$kind" in
    zsh)  printf '%s\n' "${ZDOTDIR:-$HOME}/.zshrc" ;;
    fish) fish_snippet_path ;;
    bash)
      if [[ "$os" == "darwin" ]]; then
        if   [[ -e "$HOME/.bash_profile" ]]; then printf '%s\n' "$HOME/.bash_profile"
        elif [[ -e "$HOME/.bash_login" ]];   then printf '%s\n' "$HOME/.bash_login"
        elif [[ -e "$HOME/.profile" ]];      then printf '%s\n' "$HOME/.profile"
        else printf '%s\n' "$HOME/.bash_profile"; fi
      else
        printf '%s\n' "$HOME/.bashrc"
      fi ;;
    *)    printf '%s\n' "$HOME/.profile" ;;
  esac
}

# --- 2) rc faylni zaxiralash ----------------------------------------------
backup_file() {
  local target="$1"
  [[ -e "$target" ]] || { log_info "$(t "Zaxira shart emas (fayl yo'q): %s" "$target")"; return 0; }
  local ts backup
  ts="$(date +%Y%m%d-%H%M%S)"
  backup="${target}.aicli-backup-${ts}"
  cp -p -- "$target" "$backup"
  log_success "$(t "Zaxira yaratildi: %s" "$backup")"
}

# --- 3) `aidevix` buyrug'ini wrapper sifatida joylash ---------------------
# Symlink o'rniga kichik wrapper yozamiz: u barcha platformalarda bir xil
# ishlaydi (Windows'da symlink huquqi talab qilinmaydi) va asl skriptga
# to'g'ridan-to'g'ri yo'l ko'rsatadi — shu sababli lib/common.sh doimo topiladi.
install_command() {
  chmod +x "$BIN_SRC"
  mkdir -p "$BIN_DIR"
  # Wrapper bash 3.2 da ham ishlaydi (POSIX-uslub). macOS'da tizim bash'i 3.2 —
  # Homebrew/MacPorts/Nix bash (>= 4) bor bo'lsa, shunga o'tamiz (tezroq);
  # yo'q bo'lsa 3.2 bilan davom etamiz (lib/compat.sh).
  cat >"$CMD_LINK" <<EOF
#!/usr/bin/env bash
# Aidevix CLI — avtomatik yaratilgan wrapper. Qo'lda tahrirlamang.
AIDEVIX_SH="$BIN_SRC"
if [ "\${BASH_VERSINFO:-0}" -lt 4 ] && [ -z "\${AIDEVIX_NO_REEXEC:-}" ]; then
  for b in /opt/homebrew/bin/bash /usr/local/bin/bash /opt/local/bin/bash \\
           /run/current-system/sw/bin/bash "\$HOME/.nix-profile/bin/bash"; do
    if [ -x "\$b" ] && "\$b" -c '[ "\${BASH_VERSINFO:-0}" -ge 4 ]' >/dev/null 2>&1; then
      exec "\$b" "\$AIDEVIX_SH" "\$@"
    fi
  done
fi
exec bash "\$AIDEVIX_SH" "\$@"
EOF
  chmod +x "$CMD_LINK"
  log_success "$(t "'%s' buyrug'i o'rnatildi: %s -> %s" "$CMD_NAME" "$CMD_LINK" "$BIN_SRC")"

  # macOS/Linux'da cmd/ps1 wrapper kerak emas.
  [[ "$(detect_os)" == "windows" ]] || return 0

  # Windows (cmd.exe / PowerShell) uchun wrapper'lar — `aidevix` to'g'ridan-to'g'ri
  # shu qobiqlardan ham ishlasin. Git Bash'ni PATH'dan yoki odatiy o'rnatish
  # joylaridan topadi (PATH'da bo'lmasa ham). cmd fayli CRLF bilan yoziladi.
  {
    printf '%s\n' "@echo off"
    printf '%s\n' "setlocal"
    printf '%s\n' "set \"AI_SH=$BIN_SRC\""
    cat <<'CMDEOF'
for %%I in (bash.exe) do if not "%%~$PATH:I"=="" (
  bash "%AI_SH%" %*
  exit /b %errorlevel%
)
for %%P in (
  "%ProgramFiles%\Git\bin\bash.exe"
  "%ProgramFiles(x86)%\Git\bin\bash.exe"
  "%LocalAppData%\Programs\Git\bin\bash.exe"
) do if exist "%%~P" (
  "%%~P" "%AI_SH%" %*
  exit /b %errorlevel%
)
echo [x] bash topilmadi. Git for Windows o'rnating: https://git-scm.com/download/win
exit /b 127
CMDEOF
  } | sed 's/\r$//; s/$/\r/' >"$BIN_DIR/$CMD_NAME.cmd"

  {
    printf '%s\n' "\$script = '$BIN_SRC'"
    cat <<'PS1EOF'
$ErrorActionPreference = 'Stop'
$bash = (Get-Command bash -ErrorAction SilentlyContinue).Source
if (-not $bash) {
  foreach ($p in @(
    "$env:ProgramFiles\Git\bin\bash.exe",
    "${env:ProgramFiles(x86)}\Git\bin\bash.exe",
    "$env:LOCALAPPDATA\Programs\Git\bin\bash.exe"
  )) {
    if (Test-Path $p) { $bash = $p; break }
  }
}
if (-not $bash) {
  Write-Error "bash topilmadi. Git for Windows o'rnating: https://git-scm.com/download/win"
  exit 127
}
& $bash $script @args
exit $LASTEXITCODE
PS1EOF
  } >"$BIN_DIR/$CMD_NAME.ps1"
  log_success "$(t "Windows wrapper'lar o'rnatildi: %s, %s" "$CMD_NAME.cmd" "$CMD_NAME.ps1")"
}

# --- 4) Foydalanuvchi konfiguratsiyasi ------------------------------------
# DIQQAT: repo configni NUSXALAMAYMIZ. Agentlar repo'dan (config/agents.conf)
# o'qiladi va git orqali yangilanadi; foydalanuvchi configi faqat o'zi qo'shgan
# QO'SHIMCHA agentlarni saqlaydi. Shu tufayli main'ga push qilingan yangi
# agentlar avtomatik yangilanishdan keyin hammaga ko'rinadi.
install_user_config() {
  mkdir -p "$USER_CONFIG_DIR"
  if [[ -e "$USER_CONFIG" ]]; then
    log_info "$(t "Mavjud foydalanuvchi konfiguratsiyasi saqlanib qoldi: %s" "$USER_CONFIG")"
  else
    {
      printf '# Aidevix CLI — foydalanuvchi qo\047shgan agentlar\n'
      printf '# Bu yerga "aidevix --add" yoki qo\047lda yangi agent qo\047shing.\n'
      printf '# Asosiy ro\047yxat repo\047da: config/agents.conf (avtomatik yangilanadi).\n\n'
    } >"$USER_CONFIG"
    log_success "$(t "Foydalanuvchi konfiguratsiyasi tayyorlandi: %s" "$USER_CONFIG")"
  fi
}

# --- 5) rc'ga PATH bloki (idempotent) -------------------------------------
# strip_block <fayl> — fayl mazmunini ai-cli bloksiz STDOUT'ga chiqaradi (blokdan
# oldingi, o'zimiz qo'shgan BITTA bo'sh qator ham olib tashlanadi — shunda qayta
# o'rnatish baytma-bayt bir xil natija beradi). Sof awk (BSD/GNU/mawk).
strip_block() {
  awk -v b="$MARK_BEGIN" -v e="$MARK_END" '
    { line = $0; sub(/\r$/, "", line) }          # CRLF fayllar (Git Bash + Notepad)
    skip { if (line == e) skip = 0; next }
    line == b { skip = 1; if (pend > 0) pend--; next }
    line ~ /^[ \t]*$/ { held[++pend] = $0; next }
    { for (i = 1; i <= pend; i++) print held[i]; pend = 0; print }
    END { for (i = 1; i <= pend; i++) print held[i] }
  ' "$1"
}

# remove_block_inplace <fayl> — blokni olib tashlaydi. Yozish `cat >` bilan:
# symlink (stow/chezmoi) va ruxsat (mode) saqlanadi. Qolgan mazmun bo'sh bo'lsa
# va fayl symlink bo'lmasa — fayl o'chiriladi (bo'sh ~/.bash_profile keyingi
# ~/.profile'ni "soyalab" qo'ymasin).
remove_block_inplace() {
  local f="$1" tmp
  [[ -e "$f" ]] && grep -qF "$MARK_BEGIN" "$f" 2>/dev/null || return 0
  backup_file "$f"
  tmp="$(mktemp)"
  strip_block "$f" >"$tmp"
  cat "$tmp" >"$f"
  rm -f -- "$tmp"
}

# record_created <fayl> — installer YARATGAN rc faylni eslab qoladi: uninstall faqat
# shunday fayllarni (bo'sh qolsa) o'chiradi, foydalanuvchining o'zi yaratganini emas.
record_created() {
  local list="$USER_CONFIG_DIR/created-rc"
  mkdir -p "$USER_CONFIG_DIR"
  grep -qxF -- "$1" "$list" 2>/dev/null || printf '%s\n' "$1" >>"$list"
}

# migrate_old_blocks <tanlangan-fayl> — FAQAT ziddiyatli eski joydan olib tashlaydi:
# macOS + bash da eski versiyalar bloki ~/.bashrc'ga yozgan (Terminal uni login
# shell'da o'qimaydi, ~/.bash_profile'dagi yangi blok bilan takrorlanadi). Boshqa
# shell'larning fayllariga (.zshrc va h.k.) TEGILMAYDI — ko'p-shell foydalanuvchi
# ikkala shell'da ham aidevix'ni saqlab qolsin.
migrate_old_blocks() {
  local keep="$1" f="$HOME/.bashrc"
  [[ "$(detect_os)" == "darwin" && "$(detect_shell_kind)" == "bash" ]] || return 0
  case "$(basename "$keep")" in .bash_profile|.bash_login|.profile) ;; *) return 0 ;; esac
  if [[ -e "$f" ]] && grep -qF "$MARK_BEGIN" "$f" 2>/dev/null; then
    log_info "$(t "Eski ai-cli bloki boshqa fayldan ko'chirilmoqda: %s" "$f")"
    remove_block_inplace "$f"
  fi
}

install_shell_block() {
  local rc="$1"
  mkdir -p "$(dirname "$rc")"
  [[ -e "$rc" ]] || record_created "$rc"
  touch "$rc"
  if grep -qF "$MARK_BEGIN" "$rc" 2>/dev/null; then
    log_info "$(t "Mavjud ai-cli bloki yangilanmoqda: %s" "$rc")"
    local tmp; tmp="$(mktemp)"
    strip_block "$rc" >"$tmp"
    cat "$tmp" >"$rc"
    rm -f -- "$tmp"
  fi
  # Bloklar orasida bo'sh qator (fayl bo'sh bo'lmasa) — strip_block shuni qaytaradi.
  local lead=0; [[ ! -s "$rc" ]] || lead=1
  {
    if (( lead )); then printf '\n'; fi
    printf '%s\n' "$MARK_BEGIN"
    printf '%s\n' 'export PATH="$HOME/.local/bin:$PATH"'
    # npm global bin papkasini PATH'ga qo'shamiz — yangi terminalda ham
    # npm orqali o'rnatilgan AI CLI'lar topilishi uchun.
    printf '%s\n' 'if command -v npm >/dev/null 2>&1; then'
    printf '%s\n' '  __ai_npm_prefix="$(npm config get prefix 2>/dev/null)"'
    printf '%s\n' '  if [ -n "$__ai_npm_prefix" ] && [ "$__ai_npm_prefix" != "undefined" ]; then'
    # Git Bash'da `npm config get prefix` Windows-shaklida (C:\Users\...) qaytadi.
    # Uni to'g'ridan-to'g'ri PATH'ga qo'shsak, ":" ajratgich "C:" ni bo'lib,
    # buzuq "\Users\..." yozuv hosil qiladi va npm CLI'lar ishga tushmaydi.
    # Shu sababli avval POSIX shaklga (/c/Users/...) o'tkazamiz.
    printf '%s\n' '    case "$__ai_npm_prefix" in'
    printf '%s\n' '      [A-Za-z]:*) command -v cygpath >/dev/null 2>&1 && __ai_npm_prefix="$(cygpath -u "$__ai_npm_prefix" 2>/dev/null || printf %s "$__ai_npm_prefix")" ;;'
    printf '%s\n' '    esac'
    printf '%s\n' '    case ":$PATH:" in *":$__ai_npm_prefix/bin:"*) ;; *) export PATH="$__ai_npm_prefix/bin:$PATH" ;; esac'
    printf '%s\n' '    case ":$PATH:" in *":$__ai_npm_prefix:"*) ;; *) export PATH="$__ai_npm_prefix:$PATH" ;; esac'
    printf '%s\n' '  fi'
    printf '%s\n' '  unset __ai_npm_prefix'
    printf '%s\n' 'fi'
    # `aidevix` avtomatik to'ldirish (bash va zsh). zsh qismi eval ichida — sh/dash bu faylni
    # o'qiganda zsh-sintaksisi parse xatosi bermasin. zsh `sh` emulyatsiyasida (zsh ~/.profile'ni
    # shunday o'qiydi) hech narsa qilinmaydi: `emulate` "zsh" qaytarsagina. compdef bo'lmasa
    # compinit jim ishga tushadi (aks holda "complete: command not found: compdef").
    printf '%s\n' "__ai_comp=\"$COMPLETION_SRC\""
    # shellcheck disable=SC2016  # rc faylda kengayadi
    printf '%s\n' 'if [ -n "${ZSH_VERSION:-}" ]; then'
    # shellcheck disable=SC2016
    printf '%s\n' "  eval 'if [[ \"\$(emulate 2>/dev/null)\" == zsh ]]; then"
    # shellcheck disable=SC2016
    printf '%s\n' '    (( $+functions[compdef] )) || { autoload -Uz compinit && compinit -u 2>/dev/null; }'
    printf '%s\n' '    autoload -U +X bashcompinit 2>/dev/null && bashcompinit 2>/dev/null'
    # shellcheck disable=SC2016
    printf '%s\n' '    [ -r "$__ai_comp" ] && . "$__ai_comp"'
    printf '%s\n' "  fi'"
    printf '%s\n' 'elif [ -n "${BASH_VERSION:-}" ]; then'
    # shellcheck disable=SC2016
    printf '%s\n' '  [ -r "$__ai_comp" ] && . "$__ai_comp"'
    printf '%s\n' 'fi'
    printf '%s\n' 'unset __ai_comp'
    printf '%s\n' "$MARK_END"
  } >>"$rc"
  log_success "$(t "PATH va completion yozuvlari qo'shildi: %s" "$rc")"
}

# --- 5b) fish: conf.d/aidevix.fish (fish ~/.profile'ni O'QIMAYDI) ----------
# Fayl BUTUNLAY bizniki — har safar qayta yoziladi (idempotent); mavjud bo'lsa
# avval zaxira olinadi. fish sintaksisi POSIX emas, shuning uchun alohida snippet.
# shellcheck disable=SC2016  # fish kodi ataylab bir tirnoqda — $HOME fish'da kengayadi
install_fish_snippet() {
  local f="$1" tmp
  mkdir -p "$(dirname "$f")"
  tmp="$(mktemp)"
  {
    printf '%s\n' "$MARK_BEGIN"
    printf '%s\n' 'if test -d "$HOME/.local/bin"; and not contains -- "$HOME/.local/bin" $PATH'
    printf '%s\n' '    set -gx PATH "$HOME/.local/bin" $PATH'
    printf '%s\n' 'end'
    printf 'test -r "%s"; and source "%s"\n' "$FISH_COMPLETION_SRC" "$FISH_COMPLETION_SRC"
    printf '%s\n' "$MARK_END"
  } >"$tmp"
  # Mazmun o'zgarmagan bo'lsa — hech narsa yozmaymiz va yangi zaxira ham olmaymiz.
  if [[ -f "$f" ]] && cmp -s "$tmp" "$f"; then
    log_info "$(t "Mavjud ai-cli bloki yangilanmoqda: %s" "$f")"
  else
    [[ ! -e "$f" ]] || backup_file "$f"
    cat "$tmp" >"$f"
  fi
  rm -f -- "$tmp"
  log_success "$(t "PATH va completion yozuvlari qo'shildi: %s" "$f")"
}

# print_next_steps <rc> — yakuniy "endi nima qilish kerak" xabari (platformaga qarab).
print_next_steps() {
  local rc="$1" os; os="$(detect_os)"
  local line; line="$(declare -f hr >/dev/null 2>&1 && hr 60 || printf '%.0s━' {1..60})"
  printf '\n\n' >&2
  printf '  %s%s%s\n' "${C_G1:-}" "$line" "${C_RESET:-}" >&2
  printf '  %s%s✅  %s%s  🎉\n' "${C_BOLD:-}" "${C_GREEN:-}" "$(t "TAYYOR! Aidevix CLI o'rnatildi")" "${C_RESET:-}" >&2
  printf '  %s%s%s\n\n' "${C_G4:-}" "$line" "${C_RESET:-}" >&2

  printf '  %s%s▶  %s%s\n' "${C_BOLD:-}" "${C_TITLE:-}" "$(t "ENG TEZ — shu oynaning o'zida ishlating:")" "${C_RESET:-}" >&2
  printf '\n' >&2
  # Yo'l bo'shliq/maxsus belgi bo'lsa ham to'g'ri nusxalansin (%q); sh/dash'da `source` yo'q — `.`.
  local qrc cmd="source"; printf -v qrc '%q' "$rc"
  [[ "$(detect_shell_kind)" != "other" ]] || cmd="."
  printf '        %s%s%s %s%s\n'  "${C_BOLD:-}" "${C_CYAN:-}" "$cmd" "$qrc" "${C_RESET:-}" >&2
  printf '        %s%saidevix%s\n'    "${C_BOLD:-}" "${C_CYAN:-}" "${C_RESET:-}" >&2
  printf '\n' >&2
  if [[ "$os" == "windows" ]]; then
    printf '  %s%s▶  %s%s\n' "${C_BOLD:-}" "${C_TITLE:-}" "$(t "YOKI — Git Bash oynasini YOPIB, qaytadan oching va yozing:")" "${C_RESET:-}" >&2
  else
    printf '  %s%s▶  %s%s\n' "${C_BOLD:-}" "${C_TITLE:-}" "$(t "YOKI — yangi terminal oynasini oching va yozing:")" "${C_RESET:-}" >&2
  fi
  printf '\n' >&2
  printf '        %s%saidevix%s\n'    "${C_BOLD:-}" "${C_CYAN:-}" "${C_RESET:-}" >&2
  printf '\n' >&2
  printf '  %s%s%s\n\n' "${C_G1:-}" "$line" "${C_RESET:-}" >&2
}

main() {
  if declare -f banner >/dev/null 2>&1; then
    banner "Aidevix CLI" "$(t "o'rnatish boshlanmoqda")"
  else
    printf '\n%s✦ Aidevix CLI — o\047rnatish%s\n\n' "${C_BOLD:-}" "${C_RESET:-}"
  fi

  check_prerequisites
  local rc; rc="$(detect_shell_rc)"
  log_info "$(t "Aniqlangan shell konfiguratsiyasi: %s" "$rc")"

  if [[ "$(detect_shell_kind)" == "fish" ]]; then
    install_command
    install_user_config
    install_fish_snippet "$rc"
    migrate_old_blocks "$rc"
  else
    backup_file "$rc"
    install_command
    install_user_config
    install_shell_block "$rc"
    migrate_old_blocks "$rc"
  fi

  # Foydalanuvchi `curl | bash` orqali o'rnatadi — o'sha SESSIYADA buyruq
  # avtomatik ko'rinmaydi (bola jarayon ota-shell PATH'ini o'zgartira olmaydi).
  # Shu sababli ikki yo'lni KATTA qilib, aniq ko'rsatamiz.
  print_next_steps "$rc"
}

# `source` qilinganda (testlar) main ishga tushmaydi.
if [[ "${BASH_SOURCE[0]}" == "${0}" ]]; then
  main "$@"
fi
