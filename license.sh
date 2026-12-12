#!/bin/sh
# For the seller. First check in your UPI app that the money with this reference really arrived, then:
#   ./license.sh <device code> <12-digit UTR>
# Prints the licence to send back. It works only on that phone.
set -eu
[ $# -eq 2 ] || { echo "usage: $0 <device code> <utr>" >&2; exit 1; }
key=$HOME/.android/skillshelf-license.pem
log=${SALES_LOG:-$HOME/.android/skillshelf-sales.txt}
[ -f "$key" ] || { echo "Missing $key" >&2; exit 1; }
device=$(printf %s "$1" | tr -d ' -' | tr a-f A-F)
utr=$(printf %s "$2" | tr -d ' ')
echo "$device" | grep -qxE '[0-9A-F]{12}' || { echo "Not a device code: $1" >&2; exit 1; }
echo "$utr" | grep -qxE '[0-9]{12}' || { echo "Not a UTR: $2" >&2; exit 1; }
# One payment, one phone. The same phone may ask again.
if [ -f "$log" ] && grep " $utr " "$log" | grep -qv " $device\$"; then
    echo "That UTR was already used for another phone." >&2; exit 1
fi
printf 'skillshelf-premium-v1:%s' "$device" | openssl dgst -sha256 -sign "$key" | base64 -w0 | tr '+/' '-_' | tr -d '='
echo
echo "$(date +%F) $utr $device" >> "$log"
