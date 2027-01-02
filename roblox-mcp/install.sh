#!/data/data/com.termux/files/usr/bin/bash
# Termux installer. Safe to run again to update.
set -e
SRC=${SRC:-https://raw.githubusercontent.com/lalalalalabababa2-web/Why-am-i-getting-banned/claude/hopeful-hypatia-19yw9e/roblox-mcp}
DIR="$HOME/roblox-mcp"

pkg update -y
pkg install -y nodejs-lts cloudflared android-tools ffmpeg curl

mkdir -p "$DIR"
for f in bridge.js client.luau; do
  curl -fsSL "$SRC/$f" -o "$DIR/$f.new"
  mv "$DIR/$f.new" "$DIR/$f"
done

cat > "$PREFIX/bin/roblox-mcp" <<RUN
#!/data/data/com.termux/files/usr/bin/bash
termux-wake-lock
trap termux-wake-unlock EXIT
node "$DIR/bridge.js" "\$@"
RUN
chmod +x "$PREFIX/bin/roblox-mcp"

echo
echo "Installed. Start it with: roblox-mcp"
