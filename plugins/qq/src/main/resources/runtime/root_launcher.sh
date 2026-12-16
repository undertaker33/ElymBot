#!/bin/bash

set -eu
trap 'code=$?; echo "elymbot_napcat_entry exit code: ${code}"' EXIT

export DEBIAN_FRONTEND=noninteractive
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export HOME=/root
export NAPCAT_DISABLE_PIPE=1
export NAPCAT_DISABLE_MULTI_PROCESS=1
export NAPCAT_WEBUI_PREFERRED_PORT=6099

NAPCAT_HOME="/root/napcat"
NAPCAT_CONFIG_DIR="$NAPCAT_HOME/config"
NAPCAT_ENTRY="/root/launcher.sh"
NAPCAT_LAUNCHER_SO="/root/libnapcat_launcher.so"
NAPCAT_INSTALLER_CACHE="/root/napcat-install.sh"
ONLINE_LAUNCHER_SOURCE="/root/online-launcher.cpp"
NAPCAT_CONFIG_BACKUP="/root/napcat_config_backup"
ELYMBOT_DPKG_DIR="/var/lib"
ELYMBOT_APT_STATE_DIR="/var/lib/apt"
ELYMBOT_APT_CACHE_DIR="/var/cache/apt"
DPKG_ADMINDIR="/var/lib/dpkg"
RUNTIME_SECRET_FILE="${ELYMBOT_APP_HOME:-}/runtime/config/runtime-secrets.env"
RUNTIME_ASSET_DIR="${ELYMBOT_APP_HOME:-}/runtime/assets"
BUNDLED_NAPCAT_INSTALLER_SOURCE="$RUNTIME_ASSET_DIR/napcat-installer.sh"
BUNDLED_NAPCAT_ZIP_SOURCE="$RUNTIME_ASSET_DIR/NapCat.Shell.zip"
BUNDLED_QQ_DEB_SOURCE="$RUNTIME_ASSET_DIR/QQ.deb"
BUNDLED_QQ_RPM_SOURCE="$RUNTIME_ASSET_DIR/QQ.rpm"
BUNDLED_LAUNCHER_CPP_SOURCE="$RUNTIME_ASSET_DIR/launcher.cpp"
BUNDLED_OFFLINE_DEBS_ARCHIVE="$RUNTIME_ASSET_DIR/offline-debs.tar"
OFFLINE_DEB_DIR="/root/offline-debs"

# >>> verified runtime download helpers >>>
GITHUB_RUNTIME_RELEASE_TAG="v0.2.0-alpha.1"
GITEE_RUNTIME_RELEASE_TAG="v0.2.0-alpha.1"
GITHUB_RUNTIME_RELEASE_BASE="https://github.com/undertaker33/ElymBot/releases/download/$GITHUB_RUNTIME_RELEASE_TAG"
GITEE_RUNTIME_RELEASE_BASE="https://gitee.com/untarz/elymbot-plugin-download/releases/download/$GITEE_RUNTIME_RELEASE_TAG"
QQ_SIGN_ENDPOINT="https://im.qq.com/http2rpc/gotrpc/noauth/trpc.qqntv2.urlsign.UrlSign/GetSign"
QQ_DEB_STATIC_URL="https://qqdl.gtimg.cn/qqfile/QQNTV2/9.9.38/release/94678ac2/QQ_3.2.36_261202_arm64_01.deb"
QQ_DEB_SIZE_BYTES=210101232
QQ_DEB_SHA256="e2d1d25df57ff4c705f95f479f2bbb14be6478a5d3e092bd9de475ec68d2eb80"
QQ_DEB_PACKAGE="linuxqq"
QQ_DEB_VERSION="3.2.36-55173"
QQ_DEB_ARCHITECTURE="arm64"
QQ_REQUIRED_BUILD_VERSION=53644
APT_PRIMARY_MIRROR="${ELYMBOT_APT_MIRROR:-https://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports}"
APT_FALLBACK_MIRROR="https://mirrors.ustc.edu.cn/ubuntu-ports"
APT_CURRENT_MIRROR="$APT_PRIMARY_MIRROR"
APT_SOURCES_FILE="/etc/apt/sources.list"

runtime_asset_name_allowed() {
  case "$1" in
    napcat-installer-fb84f1f7.sh|launcher-557b5ea2.cpp|NapCat.Shell-v4.18.42.zip) return 0 ;;
    *) return 1 ;;
  esac
}

github_runtime_asset_url() {
  local asset="$1"
  runtime_asset_name_allowed "$asset" || return 1
  printf '%s/%s\n' "$GITHUB_RUNTIME_RELEASE_BASE" "$asset"
}

gitee_runtime_asset_url() {
  local asset="$1"
  runtime_asset_name_allowed "$asset" || return 1
  printf '%s/%s\n' "$GITEE_RUNTIME_RELEASE_BASE" "$asset"
}

is_allowed_runtime_download_url() {
  local url="$1" asset="$2" source="$3"
  runtime_asset_name_allowed "$asset" || return 1
  case "$source" in
    github) [ "$url" = "$(github_runtime_asset_url "$asset")" ] ;;
    gitee) [ "$url" = "$(gitee_runtime_asset_url "$asset")" ] ;;
    *) return 1 ;;
  esac
}

download_runtime_source() {
  local url="$1" partial="$2" accept="$3" low_speed_guard="$4" had_partial="$5"
  local max_time="${6:-130}"
  local http_status="" curl_status=0
  local -a curl_args=(
    -fLsS
    --proto '=https'
    --proto-redir '=https'
    --connect-timeout 10
    --max-time "$max_time"
    -H "Accept: $accept"
  )
  if [ "$low_speed_guard" = "1" ]; then
    curl_args+=(--speed-limit 30720 --speed-time 10)
  fi
  curl_args+=("$url" -C - -o "$partial" --write-out '%{http_code}')

  if http_status="$(curl "${curl_args[@]}")"; then
    if [ "$had_partial" = "1" ] && [ "$http_status" = "200" ]; then
      return 75
    fi
    return 0
  else
    curl_status=$?
  fi

  if [ "$http_status" = "416" ] || [ "$curl_status" = "33" ] ||
    { [ "$had_partial" = "1" ] && [ "$http_status" = "200" ]; }; then
    return 75
  fi
  return "$curl_status"
}

runtime_retry_backoff() {
  local retry_number="$1" delay
  case "$retry_number" in
    1) delay=1 ;;
    *) delay=2 ;;
  esac
  sleep "$delay"
}

fetch_verified() {
  local url="$1" digest="$2" destination="$3" label="$4"
  local accept="${5:-application/octet-stream}" mirror_url="${6:-}"
  local max_time="${7:-130}"
  local partial="${destination}.part" source_index clean_retry_used final_retry_count
  local source_count=1 source current_url rc had_partial low_speed_guard
  local asset="${url##*/}"
  local -a source_urls=("$url")

  if [ -f "$destination" ] && printf '%s  %s\n' "$digest" "$destination" | sha256sum --check --status; then
    return 0
  fi
  if [ -f "$partial" ] && printf '%s  %s\n' "$digest" "$partial" | sha256sum --check --status; then
    mv -f "$partial" "$destination" || return $?
    return 0
  fi
  if ! is_allowed_runtime_download_url "$url" "$asset" github; then
    echo "runtime download source is not allowed: $url" >&2
    return 1
  fi
  if [ -n "$mirror_url" ]; then
    if ! is_allowed_runtime_download_url "$mirror_url" "$asset" gitee; then
      echo "runtime mirror source is not allowed: $mirror_url" >&2
      return 1
    fi
    source_urls+=("$mirror_url")
    source_count=2
  fi

  echo "downloading $label from $url"
  for ((source_index = 0; source_index < source_count; source_index += 1)); do
    current_url="${source_urls[$source_index]}"
    clean_retry_used=0
    final_retry_count=0
    low_speed_guard=0
    if [ "$source_index" = "0" ] && [ -n "$mirror_url" ]; then
      low_speed_guard=1
    fi

    while true; do
      had_partial=0
      if [ -s "$partial" ]; then had_partial=1; fi
      if download_runtime_source "$current_url" "$partial" "$accept" "$low_speed_guard" "$had_partial" "$max_time"; then
        if printf '%s  %s\n' "$digest" "$partial" | sha256sum --check --status; then
          mv -f "$partial" "$destination" || return $?
          return 0
        fi
        echo "checksum mismatch for $label from $current_url" >&2
        rm -f "$partial" || return $?
        if [ "$source_index" -lt "$((source_count - 1))" ]; then
          break
        fi
        if [ "$final_retry_count" -lt 2 ]; then
          final_retry_count=$((final_retry_count + 1))
          echo "retrying $label from final source after checksum mismatch" >&2
          runtime_retry_backoff "$final_retry_count"
          continue
        fi
        return 1
      else
        rc=$?
        if [ "$rc" = "75" ]; then
          if [ -f "$partial" ] && printf '%s  %s\n' "$digest" "$partial" | sha256sum --check --status; then
            mv -f "$partial" "$destination" || return $?
            return 0
          fi
          echo "server does not support resuming $label from $current_url" >&2
          rm -f "$partial" || return $?
          if [ "$clean_retry_used" = "0" ]; then
            clean_retry_used=1
            if [ "$source_index" = "$((source_count - 1))" ]; then
              if [ "$final_retry_count" -ge 2 ]; then return 1; fi
              final_retry_count=$((final_retry_count + 1))
              runtime_retry_backoff "$final_retry_count"
            fi
            continue
          fi
          if [ "$source_index" -lt "$((source_count - 1))" ]; then break; fi
          if [ "$final_retry_count" -lt 2 ]; then
            final_retry_count=$((final_retry_count + 1))
            runtime_retry_backoff "$final_retry_count"
            continue
          fi
          return 1
        fi
        echo "download failed for $label from $current_url; keeping partial data" >&2
        if [ "$source_index" -lt "$((source_count - 1))" ]; then
          break
        fi
        if [ "$final_retry_count" -lt 2 ]; then
          final_retry_count=$((final_retry_count + 1))
          echo "retrying $label from final source after download failure" >&2
          runtime_retry_backoff "$final_retry_count"
          continue
        fi
        return "$rc"
      fi
    done
  done
  return 1
}

is_valid_tencent_qq_signed_url() {
  local signed_url="$1" static_url="$2"
  case "$signed_url" in
    "$static_url"\?*) ;;
    *) return 1 ;;
  esac
  [ "${#signed_url}" -gt "$(( ${#static_url} + 1 ))" ] || return 1
  case "$signed_url" in
    *'#'*|*[[:space:]]*) return 1 ;;
  esac
}

request_tencent_qq_signed_url() {
  local static_url="$1" request_body response signed_url
  request_body="$(jq -cn --arg url "$static_url" '{url:$url}')" || return $?
  response="$(curl -fLsS \
    --proto '=https' \
    --proto-redir '=https' \
    --connect-timeout 10 \
    --max-time 30 \
    --request POST \
    -H 'Content-Type: application/json' \
    -H 'x-oidb: {"uint32_command":"0x9b8e","uint32_service_type":1}' \
    -H 'Origin: https://im.qq.com' \
    -H 'Referer: https://im.qq.com/' \
    --data-binary "$request_body" \
    "$QQ_SIGN_ENDPOINT")" || return $?
  signed_url="$(printf '%s' "$response" | jq -er '.data.url | strings')" || return $?
  if ! is_valid_tencent_qq_signed_url "$signed_url" "$static_url"; then
    echo "Tencent returned an unexpected QQ package URL" >&2
    return 1
  fi
  printf '%s\n' "$signed_url"
}

verify_qq_deb_identity() {
  local file="$1" expected_package="$2" expected_version="$3" expected_architecture="$4"
  [ "$(dpkg-deb -f "$file" Package 2>/dev/null)" = "$expected_package" ] || return 1
  [ "$(dpkg-deb -f "$file" Version 2>/dev/null)" = "$expected_version" ] || return 1
  [ "$(dpkg-deb -f "$file" Architecture 2>/dev/null)" = "$expected_architecture" ]
}

verify_pinned_qq_deb() {
  local file="$1" digest="$2" expected_size="$3"
  local expected_package="$4" expected_version="$5" expected_architecture="$6"
  [ -f "$file" ] || return 1
  [ "$(wc -c < "$file" | tr -d '[:space:]')" = "$expected_size" ] || return 1
  printf '%s  %s\n' "$digest" "$file" | sha256sum --check --status || return 1
  verify_qq_deb_identity "$file" "$expected_package" "$expected_version" "$expected_architecture"
}

fetch_tencent_qq_deb() {
  local destination="$1" static_url="$2" digest="$3" expected_size="$4"
  local expected_package="$5" expected_version="$6" expected_architecture="$7"
  local max_time="${8:-1800}" partial="${destination}.part"
  local attempt signed_url rc had_partial

  if verify_pinned_qq_deb "$destination" "$digest" "$expected_size" \
    "$expected_package" "$expected_version" "$expected_architecture"; then
    return 0
  fi
  if verify_pinned_qq_deb "$partial" "$digest" "$expected_size" \
    "$expected_package" "$expected_version" "$expected_architecture"; then
    mv -f "$partial" "$destination" || return $?
    return 0
  fi

  for attempt in 0 1 2; do
    if signed_url="$(request_tencent_qq_signed_url "$static_url")"; then
      had_partial=0
      if [ -s "$partial" ]; then had_partial=1; fi
      if download_runtime_source "$signed_url" "$partial" application/octet-stream 0 \
        "$had_partial" "$max_time"; then
        if verify_pinned_qq_deb "$partial" "$digest" "$expected_size" \
          "$expected_package" "$expected_version" "$expected_architecture"; then
          mv -f "$partial" "$destination" || return $?
          return 0
        fi
        echo "downloaded QQ package does not match its pinned hash or package identity" >&2
        rm -f "$partial" || return $?
        rc=1
      else
        rc=$?
        if [ "$rc" = "75" ]; then
          echo "Tencent did not resume the QQ package; restarting from byte zero" >&2
          rm -f "$partial" || return $?
        else
          echo "QQ package download failed on signed attempt $((attempt + 1))" >&2
        fi
      fi
    else
      rc=$?
      echo "could not obtain a signed URL for QQ $expected_version" >&2
    fi
    if [ "$attempt" -lt 2 ]; then runtime_retry_backoff "$((attempt + 1))"; fi
  done
  return "${rc:-1}"
}
# <<< verified runtime download helpers <<<

cd /root 2>/dev/null || cd / 2>/dev/null || true

write_progress() {
  local percent="$1"
  local label="$2"
  local mode="${3:-0}"

  if [ -n "${PROGRESS_FILE:-}" ]; then
    printf "%s\n" "$percent" > "$PROGRESS_FILE" 2>/dev/null || true
  fi
  if [ -n "${PROGRESS_LABEL_FILE:-}" ]; then
    printf "%s\n" "$label" > "$PROGRESS_LABEL_FILE" 2>/dev/null || true
  fi
  if [ -n "${PROGRESS_MODE_FILE:-}" ]; then
    printf "%s\n" "$mode" > "$PROGRESS_MODE_FILE" 2>/dev/null || true
  fi
}

load_runtime_secrets() {
  if [ -z "${ELYMBOT_APP_HOME:-}" ]; then
    echo "runtime secret source is unavailable" >&2
    exit 6
  fi
  if [ ! -f "$RUNTIME_SECRET_FILE" ]; then
    echo "runtime secret file is unavailable" >&2
    exit 6
  fi

  # shellcheck disable=SC1090
  . "$RUNTIME_SECRET_FILE"

  if [ -z "${NAPCAT_WEBUI_SECRET_KEY:-}" ] || [ -z "${NAPCAT_WEBUI_JWT_SECRET_KEY:-}" ] ||
    [ -z "${ONEBOT_WS_TOKEN:-}" ]; then
    echo "runtime secret file is incomplete" >&2
    exit 6
  fi

  export NAPCAT_WEBUI_SECRET_KEY
  export NAPCAT_WEBUI_JWT_SECRET_KEY
  export ONEBOT_WS_TOKEN
}

mark_installer_cached() {
  local cached="$1"

  if [ -n "${INSTALLER_CACHE_FILE:-}" ]; then
    printf "%s\n" "$cached" > "$INSTALLER_CACHE_FILE" 2>/dev/null || true
  fi
}

prepare_online_napcat_installer() {
  write_progress 45 "download-installer" 1
  fetch_verified \
    "$(github_runtime_asset_url 'napcat-installer-fb84f1f7.sh')" \
    'bd6a04d3f4b3fcf1bf4f33d8f02a28c829514497484cb149cc7eb27a59dc341b' \
    "$NAPCAT_INSTALLER_CACHE" 'NapCat installer' 'application/octet-stream' \
    "$(gitee_runtime_asset_url 'napcat-installer-fb84f1f7.sh')" || return $?
  fetch_verified \
    "$(github_runtime_asset_url 'launcher-557b5ea2.cpp')" \
    '4bb4c04b379cb6bb361dee6b3561ec24f85f32e13ca86a359895e9c67203e258' \
    "$ONLINE_LAUNCHER_SOURCE" 'NapCat launcher source' 'application/octet-stream' \
    "$(gitee_runtime_asset_url 'launcher-557b5ea2.cpp')" || return $?
  write_progress 55 "download-napcat" 1
  fetch_verified \
    "$(github_runtime_asset_url 'NapCat.Shell-v4.18.42.zip')" \
    '02e5ff0f79916c1e04c81c1b4590056406fb4293f1f1300c955e71fd08b2829d' \
    '/root/napcat-shell-v4.18.42.zip' 'NapCat Shell' 'application/octet-stream' \
    "$(gitee_runtime_asset_url 'NapCat.Shell-v4.18.42.zip')" 600 || return $?
  ln -sfn /root/napcat-shell-v4.18.42.zip /root/NapCat.Shell.zip
  write_progress 60 "download-napcat" 1
  fetch_tencent_qq_deb \
    '/root/QQ.deb' "$QQ_DEB_STATIC_URL" "$QQ_DEB_SHA256" "$QQ_DEB_SIZE_BYTES" \
    "$QQ_DEB_PACKAGE" "$QQ_DEB_VERSION" "$QQ_DEB_ARCHITECTURE" 1800 || return $?
  mark_installer_cached 1
}

stage_bundled_runtime_asset() {
  local source_file="$1"
  local target_file="$2"
  local required="${3:-1}"

  if [ ! -f "$source_file" ]; then
    if [ "$required" = "1" ]; then
      echo "missing bundled runtime asset: $source_file" >&2
      return 1
    fi
    return 0
  fi

  cp "$source_file" "$target_file"
}

has_bundled_napcat_installer_assets() {
  [ -f "$BUNDLED_NAPCAT_INSTALLER_SOURCE" ] \
    && [ -f "$BUNDLED_NAPCAT_ZIP_SOURCE" ] \
    && { [ -x /opt/QQ/qq ] || [ -f "$BUNDLED_QQ_DEB_SOURCE" ]; } \
    && [ -f "$BUNDLED_LAUNCHER_CPP_SOURCE" ]
}

prepare_bundled_napcat_installer() {
  if [ -z "${ELYMBOT_APP_HOME:-}" ] || [ ! -d "$RUNTIME_ASSET_DIR" ]; then
    echo "bundled runtime asset dir missing: $RUNTIME_ASSET_DIR" >&2
    return 1
  fi
  if ! has_bundled_napcat_installer_assets; then
    echo "bundled napcat installer assets unavailable under $RUNTIME_ASSET_DIR"
    return 1
  fi

  write_progress 45 "stage-bundled-installer" 1
  stage_bundled_runtime_asset "$BUNDLED_NAPCAT_INSTALLER_SOURCE" "$NAPCAT_INSTALLER_CACHE"
  chmod +x "$NAPCAT_INSTALLER_CACHE"
  stage_bundled_runtime_asset "$BUNDLED_NAPCAT_ZIP_SOURCE" "/root/NapCat.Shell.zip"
  stage_bundled_runtime_asset "$BUNDLED_QQ_DEB_SOURCE" "/root/QQ.deb" 0
  stage_bundled_runtime_asset "$BUNDLED_LAUNCHER_CPP_SOURCE" "/root/launcher.cpp"
  stage_bundled_runtime_asset "$BUNDLED_QQ_RPM_SOURCE" "/root/QQ.rpm" 0

  rm -rf "$OFFLINE_DEB_DIR"
  mkdir -p "$OFFLINE_DEB_DIR"
  if [ -f "$BUNDLED_OFFLINE_DEBS_ARCHIVE" ]; then
    tar -xf "$BUNDLED_OFFLINE_DEBS_ARCHIVE" -C "$OFFLINE_DEB_DIR"
  fi

  mark_installer_cached 1
  write_progress 55 "installer-bundled" 0
}

prepare_bundled_launcher_shim() {
  if [ -z "${ELYMBOT_APP_HOME:-}" ] || [ ! -d "$RUNTIME_ASSET_DIR" ]; then
    echo "bundled runtime asset dir missing: $RUNTIME_ASSET_DIR" >&2
    return 1
  fi
  if [ ! -f "$BUNDLED_LAUNCHER_CPP_SOURCE" ]; then
    echo "bundled launcher shim asset unavailable: $BUNDLED_LAUNCHER_CPP_SOURCE"
    return 1
  fi

  stage_bundled_runtime_asset "$BUNDLED_LAUNCHER_CPP_SOURCE" "/root/launcher.cpp"
  g++ -shared -fPIC /root/launcher.cpp -o "$NAPCAT_LAUNCHER_SO" -ldl
}

# >>> apt recovery helpers >>>
dpkg_cmd() {
  if [ "$DPKG_ADMINDIR" = "/var/lib/dpkg" ]; then
    dpkg "$@"
  else
    dpkg --admindir="$DPKG_ADMINDIR" "$@"
  fi
}

apt_cmd() {
  if [ "$DPKG_ADMINDIR" = "/var/lib/dpkg" ] \
    && [ "$ELYMBOT_APT_STATE_DIR" = "/var/lib/apt" ] \
    && [ "$ELYMBOT_APT_CACHE_DIR" = "/var/cache/apt" ]; then
    apt-get \
      -o APT::Sandbox::User=root \
      -o APT::Update::Error-Mode=any \
      -o DPkg::Lock::Timeout=30 \
      -o Dir::Etc::sourcelist="$APT_SOURCES_FILE" \
      -o Dir::Etc::sourceparts=- \
      "$@"
  else
    apt-get \
      -o APT::Sandbox::User=root \
      -o APT::Update::Error-Mode=any \
      -o DPkg::Lock::Timeout=30 \
      -o Dir::Etc::sourcelist="$APT_SOURCES_FILE" \
      -o Dir::Etc::sourceparts=- \
      -o "Dir::State=$ELYMBOT_APT_STATE_DIR" \
      -o "Dir::State::status=$DPKG_ADMINDIR/status" \
      -o "Dir::Cache=$ELYMBOT_APT_CACHE_DIR" \
      -o "DPkg::Options::=--admindir=$DPKG_ADMINDIR" \
      "$@"
  fi
}

apt_codename() {
  local codename=""
  if [ -r /etc/os-release ]; then
    codename="$(sed -n 's/^VERSION_CODENAME=//p' /etc/os-release | tr -d '"' | head -n 1)"
  fi
  if [ -z "$codename" ] && [ -r "$APT_SOURCES_FILE" ]; then
    codename="$(awk '$1 == "deb" { if ($2 ~ /^\[/) print $4; else print $3; exit }' "$APT_SOURCES_FILE")"
    codename="${codename%-updates}"
    codename="${codename%-security}"
    codename="${codename%-backports}"
  fi
  printf '%s\n' "${codename:-noble}"
}

set_apt_mirror() {
  local mirror="$1" codename temporary_file
  codename="$(apt_codename)"
  temporary_file="${APT_SOURCES_FILE}.elymbot-tmp"
  mkdir -p "$(dirname "$APT_SOURCES_FILE")"
  cat > "$temporary_file" <<EOF
deb [trusted=yes] $mirror $codename main restricted universe multiverse
deb [trusted=yes] $mirror $codename-updates main restricted universe multiverse
deb [trusted=yes] $mirror $codename-security main restricted universe multiverse
deb [trusted=yes] $mirror $codename-backports main restricted universe multiverse
EOF
  mv -f "$temporary_file" "$APT_SOURCES_FILE"
  APT_CURRENT_MIRROR="$mirror"
  export ELYMBOT_APT_MIRROR="$mirror"
}

apt_update_with_fallback() {
  set_apt_mirror "$APT_PRIMARY_MIRROR"
  if apt_cmd update; then return 0; fi
  echo "apt update failed on TUNA; retrying with domestic ubuntu-ports" >&2
  set_apt_mirror "$APT_FALLBACK_MIRROR"
  apt_cmd update
}

apt_install_with_fallback() {
  if apt_cmd install "$@"; then return 0; fi
  if [ "$APT_CURRENT_MIRROR" != "$APT_FALLBACK_MIRROR" ]; then
    echo "apt install failed on TUNA; retrying with domestic ubuntu-ports" >&2
    set_apt_mirror "$APT_FALLBACK_MIRROR"
    apt_cmd update || return $?
    apt_cmd install "$@"
    return $?
  fi
  return 1
}

verify_installed_qq_package() {
  local installed_identity installed_status build_version
  installed_identity="$(dpkg-query -W -f='${Package}|${Version}|${Architecture}' "$QQ_DEB_PACKAGE" 2>/dev/null)" || {
    echo "pinned LinuxQQ package is not installed" >&2
    return 1
  }
  if [ "$installed_identity" != "$QQ_DEB_PACKAGE|$QQ_DEB_VERSION|$QQ_DEB_ARCHITECTURE" ]; then
    echo "installed LinuxQQ identity does not match the pinned package" >&2
    return 1
  fi
  installed_status="$(dpkg-query -W -f='${Status}' "$QQ_DEB_PACKAGE" 2>/dev/null)" || {
    echo "LinuxQQ package status is unavailable after installation" >&2
    return 1
  }
  if [ "$installed_status" != "install ok installed" ]; then
    echo "LinuxQQ package is not fully configured" >&2
    return 1
  fi
  if [ ! -x /opt/QQ/qq ] || [ ! -f /opt/QQ/resources/app/package.json ]; then
    echo "pinned LinuxQQ files are unavailable after installation" >&2
    return 1
  fi
  build_version="$(jq -er '.buildVersion | tonumber' /opt/QQ/resources/app/package.json)" || {
    echo "LinuxQQ build version is unavailable after installation" >&2
    return 1
  }
  if [ "$build_version" -lt "$QQ_REQUIRED_BUILD_VERSION" ]; then
    echo "LinuxQQ build version is below the installer minimum" >&2
    return 1
  fi
}

install_verified_qq_package() {
  local alsa_package="libasound2"
  verify_pinned_qq_deb /root/QQ.deb "$QQ_DEB_SHA256" "$QQ_DEB_SIZE_BYTES" \
    "$QQ_DEB_PACKAGE" "$QQ_DEB_VERSION" "$QQ_DEB_ARCHITECTURE" || {
      echo "verified LinuxQQ package is unavailable before installation" >&2
      return 1
    }

  if apt-cache show libasound2t64 >/dev/null 2>&1; then
    alsa_package="libasound2t64"
  fi

  repair_dpkg_state || return $?
  apt_update_with_fallback || return $?
  if ! apt_install_with_fallback -f -y --allow-downgrades -qq \
    ./QQ.deb libnss3 libgbm1 "$alsa_package" libgssapi-krb5-2; then
    echo "LinuxQQ package install failed; retrying after dpkg recovery" >&2
    repair_dpkg_state || return $?
    apt_update_with_fallback || return $?
    apt_install_with_fallback -f -y --allow-downgrades -qq \
      ./QQ.deb libnss3 libgbm1 "$alsa_package" libgssapi-krb5-2 || return $?
  fi
  verify_installed_qq_package
}

prepare_writable_paths() {
  chmod 1777 /tmp || true
  [ -f "$DPKG_ADMINDIR/status" ] || cp /var/lib/dpkg/status "$DPKG_ADMINDIR/status" || true
  [ -f "$DPKG_ADMINDIR/available" ] || touch "$DPKG_ADMINDIR/available" || true
  [ -f "$DPKG_ADMINDIR/status-old" ] || cp "$DPKG_ADMINDIR/status" "$DPKG_ADMINDIR/status-old" || true
  touch "$DPKG_ADMINDIR/lock" "$DPKG_ADMINDIR/lock-frontend" || true
  chmod 666 "$DPKG_ADMINDIR/status" "$DPKG_ADMINDIR/status-old" "$DPKG_ADMINDIR/available" || true
  chmod 600 "$DPKG_ADMINDIR/lock" "$DPKG_ADMINDIR/lock-frontend" || true
}

ensure_sudo_shim() {
  if command -v sudo >/dev/null 2>&1; then
    return 0
  fi

  mkdir -p /usr/local/bin
  cat > /usr/local/bin/sudo <<'EOF'
#!/bin/sh
if [ "$#" -eq 0 ]; then
  exit 0
fi
exec "$@"
EOF
  chmod +x /usr/local/bin/sudo
  echo "installed sudo compatibility shim at /usr/local/bin/sudo"
}

repair_dpkg_state() {
  if ! command -v dpkg >/dev/null 2>&1; then
    return 0
  fi

  if dpkg_cmd --configure -a >/dev/null 2>&1; then
    return 0
  fi

  echo "dpkg recovery: first configure pass failed"
  apt_update_with_fallback || return $?
  apt_install_with_fallback -f -y || return $?
  dpkg_cmd --configure -a
}

ensure_base_packages() {
  if command -v curl >/dev/null 2>&1 \
    && command -v unzip >/dev/null 2>&1 \
    && command -v zip >/dev/null 2>&1 \
    && command -v jq >/dev/null 2>&1 \
    && command -v Xvfb >/dev/null 2>&1 \
    && command -v screen >/dev/null 2>&1 \
    && command -v xauth >/dev/null 2>&1 \
    && command -v g++ >/dev/null 2>&1; then
    write_progress 30 "base-ready" 0
    return 0
  fi

  write_progress 15 "install-base" 1
  echo "installing base dependencies from network"
  if ! repair_dpkg_state; then
    echo "dpkg recovery failed before base package installation" >&2
    return 1
  fi
  apt_update_with_fallback || return $?
  if apt_install_with_fallback -y curl ca-certificates zip unzip jq xvfb screen xauth procps g++; then
    write_progress 30 "base-ready" 0
    return 0
  fi

  echo "base package install failed, retrying after dpkg recovery"
  repair_dpkg_state || return $?
  apt_update_with_fallback || return $?
  apt_install_with_fallback -y curl ca-certificates zip unzip jq xvfb screen xauth procps g++ || return $?
  write_progress 30 "base-ready" 0
}
# <<< apt recovery helpers <<<

backup_napcat_config() {
  if [ -d "$NAPCAT_CONFIG_DIR" ]; then
    write_progress 38 "backup-config" 0
    echo "backing up napcat config"
    rm -rf "$NAPCAT_CONFIG_BACKUP"
    mkdir -p "$NAPCAT_CONFIG_BACKUP"
    cp -R "$NAPCAT_CONFIG_DIR"/. "$NAPCAT_CONFIG_BACKUP"/ 2>/dev/null || true
  fi
}

restore_napcat_config() {
  if [ -d "$NAPCAT_CONFIG_BACKUP" ]; then
    write_progress 82 "restore-config" 0
    echo "restoring napcat config"
    mkdir -p "$NAPCAT_CONFIG_DIR"
    cp -R "$NAPCAT_CONFIG_BACKUP"/. "$NAPCAT_CONFIG_DIR"/ 2>/dev/null || true
    rm -rf "$NAPCAT_CONFIG_BACKUP"
  fi
}

resolve_qq_binary() {
  local candidate
  for candidate in /opt/QQ/qq /usr/bin/qq /usr/local/bin/qq; do
    if [ -x "$candidate" ]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done

  return 1
}

ensure_virtual_display() {
  export DISPLAY="${DISPLAY:-:1}"
  export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/tmp/runtime-root}"
  export QT_X11_NO_MITSHM=1
  export LIBGL_ALWAYS_SOFTWARE=1
  export ELECTRON_OZONE_PLATFORM_HINT=x11

  mkdir -p "$XDG_RUNTIME_DIR"
  chmod 700 "$XDG_RUNTIME_DIR" 2>/dev/null || true

  if pgrep -f "Xvfb ${DISPLAY}" >/dev/null 2>&1; then
    echo "virtual display already running on ${DISPLAY}"
    return 0
  fi

  rm -f "/tmp/.X${DISPLAY#:}-lock" "/tmp/.X11-unix/X${DISPLAY#:}" 2>/dev/null || true
  mkdir -p /tmp/.X11-unix
  chmod 1777 /tmp/.X11-unix 2>/dev/null || true

  echo "starting Xvfb on ${DISPLAY}"
  nohup Xvfb "$DISPLAY" -screen 0 1280x720x24 -nolisten tcp -ac >/tmp/xvfb.log 2>&1 &

  local retries=20
  while [ "$retries" -gt 0 ]; do
    if [ -S "/tmp/.X11-unix/X${DISPLAY#:}" ]; then
      echo "virtual display ready on ${DISPLAY}"
      return 0
    fi
    sleep 0.2
    retries=$((retries - 1))
  done

  echo "failed to start Xvfb on ${DISPLAY}" >&2
  return 1
}

ensure_qq_launcher_compat() {
  local qq_bin=""
  if ! qq_bin="$(resolve_qq_binary)"; then
    echo "qq launcher compatibility: binary not found"
    return 1
  fi

  if [ -d /usr/local/bin ] || mkdir -p /usr/local/bin 2>/dev/null; then
    ln -sf "$qq_bin" /usr/local/bin/qq || true
  fi

  if [ -f "$NAPCAT_LAUNCHER_SO" ]; then
    cat > "$NAPCAT_ENTRY" <<EOF
#!/bin/bash
export DISPLAY="\${DISPLAY:-:1}"
trap "" SIGPIPE
LD_PRELOAD="$NAPCAT_LAUNCHER_SO" "$qq_bin" --no-sandbox
EOF
    chmod +x "$NAPCAT_ENTRY"
    echo "rewrote napcat launcher to bundled runtime shim using ${qq_bin}"
    return 0
  fi

  if [ -f "$NAPCAT_ENTRY" ] && grep -q 'LD_PRELOAD=./libnapcat_launcher.so qq --no-sandbox' "$NAPCAT_ENTRY"; then
    sed -i "s|LD_PRELOAD=./libnapcat_launcher.so qq --no-sandbox|LD_PRELOAD=./libnapcat_launcher.so ${qq_bin} --no-sandbox|g" "$NAPCAT_ENTRY"
    echo "patched legacy napcat launcher to use ${qq_bin}"
  fi

  return 0
}

repair_existing_napcat_install() {
  write_progress 65 "repair-existing-install" 0
  if prepare_bundled_launcher_shim; then
    echo "repaired existing napcat install with bundled launcher shim"
  else
    echo "bundled launcher shim unavailable, keeping existing napcat launcher"
  fi
  ensure_qq_launcher_compat
  mark_installer_cached 1
}

ensure_napcat_installed() {
  if [ -f "$NAPCAT_ENTRY" ] && [ -d "$NAPCAT_HOME" ]; then
    echo "existing napcat installation detected"
    repair_existing_napcat_install
    return 0
  fi

  mark_installer_cached 0
  backup_napcat_config
  rm -rf "$NAPCAT_HOME"
  rm -f "$NAPCAT_ENTRY"

  local installer_mode="bundled"
  echo "staging bundled napcat installer"
  if [ "${ELYMBOT_INSTALL_MODE:-online}" = offline ]; then
    prepare_bundled_napcat_installer
    echo "using bundled napcat installer assets"
  else
    echo "bundled napcat installer assets unavailable, falling back to upstream installer"
    prepare_online_napcat_installer || return $?
    installer_mode="upstream"
  fi

  if [ "$installer_mode" = "upstream" ]; then
    write_progress 60 "install-base" 1
    install_verified_qq_package || return $?
  fi

  write_progress 65 "run-installer" 1
  if [ "$installer_mode" = "bundled" ]; then
    echo "running bundled napcat installer"
    /bin/bash "$NAPCAT_INSTALLER_CACHE"
  else
    echo "running upstream napcat installer"
    NAPCAT_CONNECT_TIMEOUT=12 NAPCAT_DOWNLOAD_TIMEOUT=210 \
      /bin/bash "$NAPCAT_INSTALLER_CACHE" --github-proxy 0 --launcher-source "$ONLINE_LAUNCHER_SOURCE" --skip-deps
    rm -f /root/QQ.deb
  fi

  restore_napcat_config

  if [ ! -f "$NAPCAT_ENTRY" ]; then
    echo "napcat installer finished but launcher.sh is missing" >&2
    return 1
  fi

  ensure_qq_launcher_compat
}

# The stale MSF network configuration can prevent the native login connection.
reset_msf_network_config() {
  local base="$HOME/.config/QQ/global/nt_data" name=nt_mmkv_msf_united_config
  local dirs=("$base"/[mM][mM][kK][vV])
  [ "${#dirs[@]}" -eq 1 ] && [ -d "${dirs[0]}" ] || return 0
  local data="${dirs[0]}/$name" backup="$base/.elymbot-msf-backup"
  [ "$(realpath -e -- "${dirs[0]}")" = "${dirs[0]}" ] || return 0
  [ -f "$data" ] && [ ! -L "$data" ] && [ -f "$data.crc" ] && [ ! -L "$data.crc" ] || return 0
  [ ! -L "$backup" ] || return 0
  local stage target empty
  if [ ! -e "$backup" ]; then
    stage="$(mktemp -d "$base/.elymbot-msf.XXXXXXXX")" || return 0
    if ! cp -- "$data" "$data.crc" "$stage/" || ! mv -T -- "$stage" "$backup"; then
      rm -f -- "$stage/$name" "$stage/$name.crc" || true
      rmdir -- "$stage" || true
      return 0
    fi
  fi
  for target in "$backup/$name" "$backup/$name.crc"; do
    [ -f "$target" ] && [ ! -L "$target" ] || return 0
  done
  # Replace each directory entry without truncating any shared inode.
  for target in "$data" "$data.crc"; do
    empty="$(mktemp "$base/.elymbot-msf.XXXXXXXX")" || return 0
    if ! mv -fT -- "$empty" "$target"; then
      rm -f -- "$empty" || true
      return 0
    fi
  done
}

write_runtime_config() {
  write_progress 90 "write-config" 0
  mkdir -p "$NAPCAT_CONFIG_DIR"
  echo "writing local NapCat runtime config"
  cat > "$NAPCAT_CONFIG_DIR/webui.json" <<EOF
{
  "host": "127.0.0.1",
  "port": 6099,
  "token": "${NAPCAT_WEBUI_SECRET_KEY}",
  "disableWebUI": false
}
EOF
  cat > "$NAPCAT_CONFIG_DIR/onebot11.json" <<EOF
{
  "network": {
    "httpServers": [],
    "httpClients": [],
    "websocketServers": [],
    "websocketClients": [
      {
        "name": "WsClient",
        "enable": true,
        "url": "ws://127.0.0.1:6199/ws",
        "messagePostFormat": "array",
        "reportSelfMessage": false,
        "reconnectInterval": 5000,
        "token": "${ONEBOT_WS_TOKEN}",
        "debug": false,
        "heartInterval": 30000
      }
    ]
  },
  "musicSignUrl": "",
  "enableLocalFile2Url": false,
  "parseMultMsg": false
}
EOF
}

write_progress 10 "prepare-container" 0
load_runtime_secrets
prepare_writable_paths
ensure_sudo_shim
if [ "${ELYMBOT_INSTALL_MODE:-online}" = offline ]; then
  if ! has_bundled_napcat_installer_assets; then
    echo "offline runtime assets are incomplete" >&2
    exit 7
  fi
else
  ensure_base_packages
fi
ensure_napcat_installed
ensure_virtual_display
write_runtime_config
reset_msf_network_config

write_progress 96 "start-napcat" 1
echo "starting napcat launcher"
exec /bin/bash "$NAPCAT_ENTRY"
