#!/bin/bash
# Installs the SESTACON-ONLY agent into ~/.kiro/agents with this repo's absolute path and validates it.
#   sestacon - knowledge agent that talks to the Sestacon REST API :18080 (no gateway, no Dylext).
# For the full stack agent (Dylext + Sestacon via the gateway) install from the dylext-gateway repo.
set -eu
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
DEST_DIR="${KIRO_AGENTS_DIR:-$HOME/.kiro/agents}"
mkdir -p "$DEST_DIR"
mkdir -p "$HOME/.kiro/skills/sestacon-docs"
cp "$HERE/skills/sestacon-docs/SKILL.md" "$HOME/.kiro/skills/sestacon-docs/SKILL.md"

for agent in sestacon; do
  DEST="$DEST_DIR/$agent.json"
  [ -f "$DEST" ] && cp "$DEST" "$DEST.bak"
  sed -e "s#__REPO__#$REPO#g" "$HERE/$agent.json" > "$DEST"
  echo "installed $DEST"
  kiro-cli agent validate --path "$DEST"
done
echo "sestacon-only agent installed (REST :18080; no gateway, no Dylext)"
