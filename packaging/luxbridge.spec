Name:           luxbridge
Version:        1.5.0
Release:        1%{?dist}
Summary:        Android-powered automatic brightness for external monitors
License:        LicenseRef-LuxBridge
URL:            https://github.com/ThePalmori/LuxBridge
Source0:        %{name}-%{version}.tar.gz
BuildArch:      noarch
Requires:       python3 >= 3.10
Requires:       python3-gobject
Requires:       gtk4
Requires:       libadwaita >= 1.5
Requires:       ddcutil
Requires:       openssl
Requires:       iproute
Requires:       /usr/bin/qrencode
Requires:       systemd

%description
Set brightness over DDC/CI using ambient-light readings from a paired
Android phone on the local network. Includes a GTK interface and a user service.

%prep
%autosetup -n %{name}-%{version}

%install
bash packaging/stage-linux.sh "%{buildroot}"

%files
/usr/bin/luxbridge
/usr/lib/luxbridge/
/usr/lib/systemd/user/luxbridge.service
/usr/share/applications/ru.luxbridge.Desktop.desktop
/usr/share/icons/hicolor/128x128/apps/ru.luxbridge.Desktop.png
%doc /usr/share/doc/luxbridge/
