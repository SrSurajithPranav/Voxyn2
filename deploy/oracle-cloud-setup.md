# Hosting VOXYN Gateway Proxy on Oracle Cloud Always Free (₹0/month)

This guide deploys [`server/voxyn-proxy.js`](../server/voxyn-proxy.js) on an **Oracle Cloud Always Free** Ampere A1 ARM VM (up to 4 OCPUs, 24 GB RAM) with automatic HTTPS via Caddy.

## 1. Create the Always Free VM
1. Sign up for Oracle Cloud Free Tier and select your home region.
2. Create a Compute instance:
   - **Image**: Ubuntu 24.04 Minimal (ARM64)
   - **Shape**: `VM.Standard.A1.Flex` (Always Free eligible — e.g. 2 OCPUs, 12 GB RAM)
3. In your VCN **Security List** (and inside Ubuntu `ufw`), allow inbound TCP **80** and **443** (keep `5901` bound to `127.0.0.1`).

## 2. Install Node.js 22 & Clone Voxyn2
```bash
sudo apt-get update && sudo apt-get install -y curl git debian-keyring debian-archive-keyring apt-transport-https
curl -fsSL https://deb.nodesource.com/setup_22.x | sudo -E bash -
sudo apt-get install -y nodejs
git clone https://github.com/SrSurajithPranav/Voxyn2.git
cd Voxyn2
```

## 3. Configure Environment & Start as systemd Service
Create `/etc/voxyn-proxy.env` (never commit this file):
```env
HOST=127.0.0.1
PORT=5901
GROQ_API_KEY=your_free_groq_key_here
VOXYN_CLIENT_TOKENS=random_token_for_your_phone
RATE_LIMIT_PER_MIN=60
```

Create `/etc/systemd/system/voxyn-proxy.service`:
```ini
[Unit]
Description=VOXYN Gateway Proxy
After=network.target

[Service]
EnvironmentFile=/etc/voxyn-proxy.env
WorkingDirectory=/home/ubuntu/Voxyn2
ExecStart=/usr/bin/node /home/ubuntu/Voxyn2/server/voxyn-proxy.js
Restart=always
User=ubuntu

[Install]
WantedBy=multi-user.target
```

Enable and start:
```bash
sudo systemctl daemon-reload
sudo systemctl enable --now voxyn-proxy
curl http://127.0.0.1:5901/health
```

## 4. Enable Free HTTPS with Caddy
```bash
sudo apt-get install -y caddy
```
Edit `/etc/caddy/Caddyfile`:
```caddy
your-subdomain.duckdns.org {
    reverse_proxy 127.0.0.1:5901
}
```
```bash
sudo systemctl reload caddy
```

Now your proxy runs 24/7 over HTTPS for **₹0/month** with Bearer auth, per-client rate limiting, and zero prompt logging.
