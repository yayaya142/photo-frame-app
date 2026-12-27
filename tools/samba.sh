#!/bin/bash
# A real Samba server for the tests, on port 4450: samba.sh <folder with photos>. Needs root and the samba package.
set -e
D=$(realpath "$1"); W=$(mktemp -d); chmod 755 "$W"
id frame > /dev/null 2>&1 || useradd -M -s /usr/sbin/nologin frame
cat > "$W/smb.conf" <<C
[global]
server role = standalone server
smb ports = 4450
map to guest = Bad User
server min protocol = SMB2_02
private dir = $W
state directory = $W
cache directory = $W
lock directory = $W
pid directory = $W
ncalrpc dir = $W/rpc
passdb backend = tdbsam:$W/passdb.tdb
log file = $W/log
load printers = no
disable spoolss = yes
[Photos]
path = $D
read only = no
valid users = frame
force user = root
[Secret]
path = $D
valid users = frame
force user = root
smb encrypt = required
[Open]
path = $D
guest ok = yes
force user = root
C
printf 'test-password\ntest-password\n' | smbpasswd -c "$W/smb.conf" -s -a frame > /dev/null
smbd -s "$W/smb.conf" -D
echo "$W"
