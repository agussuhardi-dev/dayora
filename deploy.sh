#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
remote="${DEPLOY_USER:-$USER}@${DEPLOY_HOST:-10.1.10.18}"
remote_dir="${DEPLOY_DIR:-/opt/dayora}"
tag="${DEPLOY_TAG:-$(git -C "$root" rev-parse --short HEAD)}"
platform="${DEPLOY_PLATFORM:-linux/amd64}"

command -v docker >/dev/null || { echo 'Docker tidak ditemukan.' >&2; exit 1; }
docker buildx version >/dev/null 2>&1 || { echo 'Docker Buildx tidak ditemukan.' >&2; exit 1; }
command -v ssh >/dev/null || { echo 'SSH tidak ditemukan.' >&2; exit 1; }
command -v scp >/dev/null || { echo 'SCP tidak ditemukan.' >&2; exit 1; }
[[ -f "$root/.env" ]] || { echo '.env tidak ditemukan.' >&2; exit 1; }
if ! compose_env="$(env -u DAYORA_GO_DATABASE_URL docker compose --project-directory "$root" \
  --env-file "$root/.env" -f "$root/compose.yaml" config --environment)"; then
  exit 1
fi
go_dsn="$(sed -n 's/^DAYORA_GO_DATABASE_URL=//p' <<< "$compose_env")"
firebase_file="$(sed -n 's/^FIREBASE_CREDENTIALS_FILE=//p' <<< "$compose_env")"
unset compose_env
case "$go_dsn" in
  postgres://*|postgresql://*) ;;
  *) echo 'Isi DAYORA_GO_DATABASE_URL di .env dengan URL postgres:// atau postgresql:// untuk database Go. Format JDBC tidak didukung.' >&2; exit 1 ;;
esac
unset go_dsn
ssh_opts=(-o BatchMode=yes -o ConnectTimeout=15 -o ConnectionAttempts=1 -o ServerAliveInterval=10 -o ServerAliveCountMax=2)

backend_image="dayora-backend:${tag}"
frontend_image="dayora-frontend:${tag}"

echo "Cek koneksi SSH ke $remote..."
ssh "${ssh_opts[@]}" "$remote" true || { echo "VM tidak dapat dijangkau via SSH: $remote" >&2; exit 1; }

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/dayora-deploy.XXXXXXXX")"
archive="$work_dir/images.tar.gz"
cloudflared_archive="$work_dir/cloudflared.tar"
stage_dir=""
cleanup() {
  rm -f -- "$archive" "$cloudflared_archive"
  rmdir -- "$work_dir" || true
  if [[ -n "$stage_dir" ]]; then
    printf -v staged_cleanup 'rm -f -- %q %q %q %q %q %q; rmdir -- %q' \
      "$stage_dir/images.tar.gz" "$stage_dir/cloudflared.tar" "$stage_dir/compose.yaml" \
      "$stage_dir/.env" "$stage_dir/.env.next" "$stage_dir/firebase.json" "$stage_dir"
    ssh "${ssh_opts[@]}" "$remote" "$staged_cleanup" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

echo "Build image untuk $platform..."
docker buildx build --platform "$platform" --load -t "$backend_image" "$root/backend-go"
docker buildx build --platform "$platform" --load -t "$frontend_image" "$root/frontend"

echo "Download Cloudflare Tunnel untuk $platform..."
docker pull --platform "$platform" cloudflare/cloudflared:latest
docker image save --platform "$platform" -o "$cloudflared_archive" cloudflare/cloudflared:latest

echo 'Export image...'
docker save "$backend_image" "$frontend_image" | gzip > "$archive"

echo "Deploy ke $remote..."
printf -v make_stage 'umask 077; mkdir -p -- %q && mktemp -d %q' "$remote_dir" "$remote_dir/.deploy.XXXXXXXX"
stage_dir="$(ssh "${ssh_opts[@]}" "$remote" "$make_stage")"
scp "${ssh_opts[@]}" "$archive" "$cloudflared_archive" "$root/compose.yaml" "$root/.env" "$remote:$stage_dir/"

firebase_file="${firebase_file:-./secrets/dayora-firebase.json}"
if [[ "$firebase_file" != /* ]]; then
  firebase_file="$root/$firebase_file"
fi
if [[ -f "$firebase_file" ]]; then
  scp "${ssh_opts[@]}" "$firebase_file" "$remote:$stage_dir/firebase.json"
fi

printf -v remote_script 'bash -s -- %q %q %q' "$remote_dir" "$tag" "$stage_dir"
ssh "${ssh_opts[@]}" "$remote" "$remote_script" <<'REMOTE'
set -euo pipefail
umask 077
remote_dir="$1"
tag="$2"
stage_dir="$3"
cd "$remote_dir"
docker load < "$stage_dir/images.tar.gz"
cloudflared_image="$(docker load -i "$stage_dir/cloudflared.tar" | sed -n 's/^Loaded image ID: //p; s/^Loaded image: //p' | tail -1)"
[[ -n "$cloudflared_image" ]] || { echo 'Cloudflared image gagal dimuat.' >&2; exit 1; }
docker tag "$cloudflared_image" cloudflare/cloudflared:latest

export DEPLOY_TAG="$tag"
unset DAYORA_GO_DATABASE_URL
stage_compose=(docker compose --project-directory "$remote_dir" --env-file "$stage_dir/.env" -f "$stage_dir/compose.yaml")
export DAYORA_DEPLOY_ENV_FILE="$stage_dir/.env"
echo 'Memeriksa koneksi PostgreSQL dan menjalankan migrasi Go...'
# Keep Compose from reading the rest of this script from SSH stdin.
if ! FIREBASE_CREDENTIALS_FILE=/dev/null "${stage_compose[@]}" \
  run --rm --no-deps --pull never -T backend dayora migrate </dev/null; then
  echo 'Migrasi backend Go gagal. Deployment dihentikan sebelum mengganti container.' >&2
  exit 1
fi
unset DAYORA_DEPLOY_ENV_FILE

if [[ -f "$stage_dir/firebase.json" ]]; then
  mkdir -p -m 700 secrets
  if [[ -d secrets/dayora-firebase.json ]]; then
    rmdir secrets/dayora-firebase.json
  fi
  chmod 640 "$stage_dir/firebase.json"
  mv -f -- "$stage_dir/firebase.json" secrets/dayora-firebase.json
fi
if [[ -f secrets/dayora-firebase.json ]]; then
  # The non-root backend gets group read access through its file bind mount.
  chmod 700 secrets
  chmod 640 secrets/dayora-firebase.json
  firebase_gid="$(stat -c '%g' secrets/dayora-firebase.json)"
  awk '!/^(DEPLOY_TAG|FIREBASE_CREDENTIALS_FILE|FIREBASE_CREDENTIALS_GID)=/' "$stage_dir/.env" > "$stage_dir/.env.next"
  printf 'FIREBASE_CREDENTIALS_FILE=./secrets/dayora-firebase.json\nFIREBASE_CREDENTIALS_GID=%s\n' "$firebase_gid" >> "$stage_dir/.env.next"
else
  awk '!/^DEPLOY_TAG=/' "$stage_dir/.env" > "$stage_dir/.env.next"
fi
printf 'DEPLOY_TAG=%s\n' "$tag" >> "$stage_dir/.env.next"
mv -f -- "$stage_dir/.env.next" .env
mv -f -- "$stage_dir/compose.yaml" compose.yaml

if ! docker compose up -d --no-build --pull never --remove-orphans --wait --wait-timeout 180; then
  docker compose ps --all >&2 || true
  docker compose logs --no-color --tail=80 backend >&2 || true
  exit 1
fi

# Simpan image aktif dan satu rilis sebelumnya untuk rollback; hapus tag Dayora lebih lama.
for repository in dayora-backend dayora-frontend; do
  docker image ls "$repository" --format '{{.CreatedAt}}|{{.Repository}}:{{.Tag}}' |
    sort -r |
    sed -n '3,$s/^[^|]*|//p' |
    xargs -r docker image rm
done
docker image prune -f
docker compose ps
docker system df
echo "Deploy selesai: $tag"
REMOTE

echo "Deploy selesai ke $remote"
