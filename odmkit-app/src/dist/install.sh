#!/bin/sh
# Installs odmkit for this user (no admin rights): ~/.local/share/odmkit, with a link in ~/.local/bin.
set -e
here=$(cd "$(dirname "$0")" && pwd)
version=$(cat "$here/VERSION")
prog="$HOME/.local/share/odmkit"
mkdir -p "$prog/versions/$version"
cp "$here"/odmkit.jar "$here"/VERSION "$here"/odmkit "$here"/odmkit.cmd "$here"/uninstall.sh "$here"/uninstall.cmd "$prog/versions/$version/"
cp "$here/odmkit" "$here/uninstall.sh" "$prog/"
chmod +x "$prog/odmkit" "$prog/uninstall.sh"
printf '%s\n' "$version" > "$prog/current"
mkdir -p "$HOME/.local/bin"
ln -sf "$prog/odmkit" "$HOME/.local/bin/odmkit"
echo "odmkit $version installed in $prog."
case ":$PATH:" in
  *":$HOME/.local/bin:"*) ;;
  *) echo "Add $HOME/.local/bin to your PATH (for example in ~/.zshrc or ~/.bashrc)." ;;
esac
echo "Open a new terminal and run: odmkit setup"
