#!/bin/sh
# Upload the server to AGENT_HOST from tools/.env. The proxy, ports 80/443 and other people's containers are not touched.
set -e
cd "$(dirname "$0")"
. ../tools/.env; H="${AGENT_HOST:?set it in tools/.env}"; N=v24.12.0
npx tsc --noEmit
ssh $H "id overform >/dev/null 2>&1 || useradd --system --home /opt/overform --shell /usr/sbin/nologin overform; mkdir -p /opt/overform/app /opt/overform/data /opt/overform/etc
[ -x /opt/overform/node ] || { cd /tmp && mkdir -p ltnode && cd ltnode && curl -fsSLO https://nodejs.org/dist/$N/node-$N-linux-x64.tar.xz && curl -fsSL https://nodejs.org/dist/$N/SHASUMS256.txt | grep linux-x64.tar.xz | sha256sum -c - && tar xJf node-$N-linux-x64.tar.xz --strip-components=2 node-$N-linux-x64/bin/node && mv node /opt/overform/node && cd / && rm -rf /tmp/ltnode; }"
COPYFILE_DISABLE=1 tar czf - --no-xattrs src package.json node_modules/ws node_modules/undici | ssh $H "rm -rf /opt/overform/app.new && mkdir -p /opt/overform/app.new && tar xzf - -C /opt/overform/app.new && rm -rf /opt/overform/app && mv /opt/overform/app.new /opt/overform/app && chown -R root:root /opt/overform/app && chmod -R a+rX /opt/overform/app /opt/overform/node && chmod 755 /opt/overform"
COPYFILE_DISABLE=1 tar czf - --no-xattrs -C ../.secrets cert.pem key.pem env | ssh $H "tar xzf - -C /opt/overform/etc"
ssh $H "cat > /etc/systemd/system/overform.service" < overform.service
ssh $H "chown -R overform:overform /opt/overform/data /opt/overform/etc; chmod 700 /opt/overform/etc /opt/overform/data; chmod 600 /opt/overform/etc/*; systemctl daemon-reload; systemctl enable -q overform; systemctl restart overform; sleep 1.5; systemctl --no-pager -n 5 status overform | tail -8"
