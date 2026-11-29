#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
project=$PWD
version=$(<VERSION)
output="$project/dist"
mkdir -p "$output"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

package="${1:-all}"
case "$package" in
    deb|rpm|arch|all) ;;
    *) printf 'Usage: %s [deb|rpm|arch|all]\n' "$0" >&2; exit 2 ;;
esac

if [[ $package == deb || $package == all ]]; then
    root="$work/deb"
    bash packaging/stage-linux.sh "$root"
    mkdir -p "$root/DEBIAN"
    cat > "$root/DEBIAN/control" <<CONTROL
Package: luxbridge
Version: $version-1
Architecture: all
Section: utils
Priority: optional
Maintainer: LuxBridge contributors <341038020+ThePalmori@users.noreply.github.com>
Homepage: https://github.com/ThePalmori/LuxBridge
Depends: python3 (>= 3.10), python3-gi, gir1.2-gtk-4.0, gir1.2-adw-1 (>= 1.5), ddcutil, openssl, iproute2, qrencode, systemd
Description: Android-powered automatic brightness for external monitors
 Set brightness over DDC/CI using ambient-light readings from a paired Android
 phone on the local network. Includes a GTK interface and a user service.
CONTROL
    install -Dm644 NOTICE "$root/usr/share/doc/luxbridge/copyright"
    dpkg-deb --root-owner-group --build "$root" "$output/luxbridge_${version}-1_all.deb"
fi

if [[ $package == rpm || $package == all ]]; then
    mkdir -p "$work"/rpm/{SOURCES,RPMS} "$work/luxbridge-$version"
    cp -r linux packaging README.md README.ru.md NOTICE "$work/luxbridge-$version/"
    tar -czf "$work/rpm/SOURCES/luxbridge-$version.tar.gz" -C "$work" "luxbridge-$version"
    rpm --dbpath "$work/rpm/db" --initdb
    rpmbuild -bb --define "_dbpath $work/rpm/db" --define "_buildhost luxbridge-build" \
        --define "_topdir $work/rpm" "$project/packaging/luxbridge.spec"
    cp "$work/rpm/RPMS/noarch/"*.rpm "$output/"
fi

if [[ $package == arch || $package == all ]]; then
    mkdir "$work/arch"
    cp -r linux packaging README.md README.ru.md NOTICE "$work/arch/"
    cp packaging/PKGBUILD "$work/arch/"
    (cd "$work/arch" && PKGDEST="$output" PKGEXT=.pkg.tar.zst makepkg --nodeps --noconfirm)
fi
