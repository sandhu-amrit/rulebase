#!/bin/sh
# Removes the odmkit program and its link. Run 'odmkit uninstall' first to disconnect assistants.
prog="$HOME/.local/share/odmkit"
rm -f "$HOME/.local/bin/odmkit"
rm -rf "$prog"
echo "Removed $prog."
