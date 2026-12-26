#!/bin/bash
# Makes the .deb out of the two built programs: package.sh <folder with the programs> <folder for the package>
# It needs dpkg-dev and desktop-file-utils. See README.md for the whole build.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$here/..
built=$1
out=$2
version=$(sed -n 's/^version = "\(.*\)"/\1/p' "$root/Companion/Cargo.toml" | head -1)+linux$(cat "$here/revision")
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
tree=$work/newexplorer-companion
lib=$tree/usr/lib/newexplorer-companion

install -Dm755 "$built/newexplorer-companion" "$lib/newexplorer-companion"
install -Dm755 "$built/NewExplorerCompanion" "$lib/newexplorer-companion-window"
mkdir -p "$tree/usr/bin"
ln -s ../lib/newexplorer-companion/newexplorer-companion "$tree/usr/bin/newexplorer-companion"
desktop-file-validate "$here/newexplorer-companion.desktop"
install -Dm644 "$here/newexplorer-companion.desktop" "$tree/usr/share/applications/newexplorer-companion.desktop"
install -Dm644 "$root/Windows/Desktop/icons/icon.png" "$tree/usr/share/icons/hicolor/256x256/apps/newexplorer-companion.png"
install -Dm644 "$here/ufw-profile" "$tree/etc/ufw/applications.d/newexplorer-companion"
install -Dm644 "$here/70-newexplorer-companion.rules" "$tree/usr/lib/udev/rules.d/70-newexplorer-companion.rules"
mkdir -p "$tree/usr/share/doc/newexplorer-companion"
{ echo "NewExplorer Companion, https://github.com/amine-builds/Newexplorer"; echo "License: $(sed -n 's/^license = "\(.*\)"/\1/p' "$root/Companion/Cargo.toml")"
  echo; echo "It contains the font Inter:"; echo; cat "$root/Companion/ui/Inter-LICENSE.txt"; } > "$tree/usr/share/doc/newexplorer-companion/copyright"

# The libraries that the two programs need, by the names of their packages.
mkdir -p "$work/debian" "$tree/DEBIAN"
printf 'Source: newexplorer-companion\n\nPackage: newexplorer-companion\nArchitecture: amd64\n' > "$work/debian/control"
needs=$(cd "$work" && dpkg-shlibdeps -O "$lib/newexplorer-companion" "$lib/newexplorer-companion-window" 2>/dev/null | sed -n 's/^shlibs:Depends=//p')
test -n "$needs"
cat > "$tree/DEBIAN/control" <<CONTROL
Package: newexplorer-companion
Version: $version
Architecture: amd64
Maintainer: NewExplorer <newexplorer@localhost>
Installed-Size: $(du -sk "$tree/usr" | cut -f1)
Depends: $needs, libglib2.0-bin, xdg-utils
Section: utils
Priority: optional
Homepage: https://github.com/amine-builds/Newexplorer
Description: Two-pane file manager that opens your phone's files over Wi-Fi
 NewExplorer Companion shows the files of this PC in two panes, and the files
 and photos of a paired phone that runs NewExplorer. The phone can open one
 folder of this PC. Everything stays between the two over an encrypted
 connection.
CONTROL
echo /etc/ufw/applications.d/newexplorer-companion > "$tree/DEBIAN/conffiles"
install -m755 "$here/prerm" "$here/postinst" "$tree/DEBIAN/"
mkdir -p "$out"
dpkg-deb --root-owner-group -Zxz --build "$tree" "$out/newexplorer-companion_${version}_amd64.deb"
