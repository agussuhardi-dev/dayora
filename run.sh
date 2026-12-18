#!/usr/bin/env bash
set -euo pipefail
export NG_CLI_ANALYTICS=false

mode=local
case "${1:-}" in
  "") ;;
  --remote) mode=remote ;;
  -h|--help) echo 'Penggunaan: ./run.sh [--remote]'; exit 0 ;;
  *) echo 'Penggunaan: ./run.sh [--remote]' >&2; exit 2 ;;
esac
if (( $# > 1 )); then
  echo 'Penggunaan: ./run.sh [--remote]' >&2
  exit 2
fi

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -f "$root/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$root/.env"
  set +a
fi

for program in npm curl; do
  command -v "$program" >/dev/null || { echo "$program tidak ditemukan." >&2; exit 1; }
done
[[ -d "$root/frontend/node_modules" ]] || { echo 'Jalankan npm install di frontend terlebih dahulu.' >&2; exit 1; }

if command -v go >/dev/null; then
  go_command=(go)
elif command -v mise >/dev/null; then
  go_command=(mise exec go@1.25 -- go)
else
  echo 'Pasang Go 1.25 atau mise terlebih dahulu.' >&2
  exit 1
fi

use_local_compose=false
if [[ "$mode" == local ]]; then
  if [[ -n "${DAYORA_GO_DATABASE_URL:-}" ]]; then
    export DAYORA_GO_DATABASE_URL
  elif [[ -n "${DATABASE_URL:-}" ]]; then
    export DAYORA_GO_DATABASE_URL="$DATABASE_URL"
  else
    command -v docker >/dev/null || { echo 'Docker tidak ditemukan.' >&2; exit 1; }
    use_local_compose=true
    export DAYORA_GO_DATABASE_URL='postgresql://dayora:dayora-dev@127.0.0.1:55433/dayora_go?sslmode=disable'
  fi
else
  DAYORA_GO_DATABASE_URL="${DAYORA_GO_DATABASE_URL:-${DATABASE_URL:-}}"
  : "${DAYORA_GO_DATABASE_URL:?Isi DATABASE_URL atau DAYORA_GO_DATABASE_URL di .env untuk --remote}"
  export DAYORA_GO_DATABASE_URL
fi

export DAYORA_LISTEN=127.0.0.1:8080 DAYORA_GO_LISTEN=127.0.0.1:8080 SESSION_COOKIE_SECURE=false
export DAYORA_API_PROXY_TARGET=http://127.0.0.1:8080

if [[ -n "${FIREBASE_PROJECT_ID:-}" ]]; then
  adc_path="${GOOGLE_APPLICATION_CREDENTIALS:-${FIREBASE_CREDENTIALS_FILE:-}}"
  if [[ -n "$adc_path" ]]; then
    [[ "$adc_path" == /* ]] || adc_path="$root/$adc_path"
    if [[ ! -f "$adc_path" && -n "${FIREBASE_CREDENTIALS_FILE:-}" ]]; then
      adc_path="$FIREBASE_CREDENTIALS_FILE"
      [[ "$adc_path" == /* ]] || adc_path="$root/$adc_path"
    fi
    if [[ -f "$adc_path" ]]; then
      export GOOGLE_APPLICATION_CREDENTIALS="$adc_path"
    else
      echo 'Peringatan: file kredensial Firebase tidak ditemukan. FCM dinonaktifkan untuk sesi ini.' >&2
      unset FIREBASE_PROJECT_ID GOOGLE_APPLICATION_CREDENTIALS
    fi
  fi
fi

if [[ -n "${DAYORA_BOOTSTRAP_ADMIN_USERNAME:-}" && -z "${DAYORA_BOOTSTRAP_ADMIN_PASSWORD:-}" ]]; then
  echo 'DAYORA_BOOTSTRAP_ADMIN_PASSWORD wajib jika username bootstrap diatur.' >&2
  exit 1
fi

for port in 8080 4200; do
  if (echo > "/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "Port $port sudah dipakai. Hentikan proses yang menggunakannya sebelum menjalankan Dayora." >&2
    exit 1
  fi
done

if [[ "$use_local_compose" == true ]]; then
  echo 'Database Go PostgreSQL lokal dayora_go pada 127.0.0.1:55433'
  docker compose -p dayora-go -f "$root/backend-go/compose.yaml" up -d --wait
else
  echo 'Database Go menggunakan DATABASE_URL / DAYORA_GO_DATABASE_URL dari .env'
fi

# Give the two launchers separate process groups for clean shutdown of their children.
set -m
backend_pid=""
frontend_pid=""
binary_dir="$(mktemp -d "${TMPDIR:-/tmp}/dayora-go.XXXXXX")"

cleanup() {
  for pid in "$frontend_pid" "$backend_pid"; do
    if [[ -n "$pid" ]]; then
      kill -TERM -- "-$pid" 2>/dev/null || true
    fi
  done
  wait 2>/dev/null || true
  rm -f "$binary_dir/dayora"
  rmdir "$binary_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

wait_until_ready() {
  local label="$1" pid="$2" url="$3" attempt
  for ((attempt=0; attempt<120; attempt++)); do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "$label berhenti sebelum siap. Periksa log di atas." >&2
      return 1
    fi
    if curl --silent --fail --max-time 2 "$url" >/dev/null; then
      return 0
    fi
    sleep 1
  done
  echo "$label belum siap setelah menunggu. Periksa log di atas." >&2
  return 1
}

(cd "$root/backend-go" && "${go_command[@]}" build -o "$binary_dir/dayora" ./cmd/dayora)
"$binary_dir/dayora" migrate
"$binary_dir/dayora" &
backend_pid=$!
echo 'Menunggu backend Go…'
wait_until_ready 'Backend' "$backend_pid" 'http://127.0.0.1:8080/actuator/health'

(cd "$root/frontend" && exec npm start -- --host 127.0.0.1 --port 4200) &
frontend_pid=$!
wait_until_ready 'Frontend' "$frontend_pid" 'http://127.0.0.1:4200/'

echo 'Backend: http://127.0.0.1:8080'
echo 'Frontend: http://127.0.0.1:4200'
echo 'Ctrl+C menghentikan backend dan frontend. PostgreSQL lokal tetap berjalan.'

while kill -0 "$backend_pid" 2>/dev/null && kill -0 "$frontend_pid" 2>/dev/null; do
  sleep 1
done
echo 'Salah satu proses berhenti; menghentikan proses lainnya.' >&2
exit 1
