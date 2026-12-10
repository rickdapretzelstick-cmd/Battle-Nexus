# Putting the Battle Nexus backend online (Oracle Cloud, free)

This is a one-time setup, about 20 minutes. Afterwards every player just installs the mod and is online: no config, no port forwarding.

Everything you need is in this folder:
- `install-from-windows.ps1`, which you run on your PC
- `setup.sh`, which runs on the server by itself
- `backend-0.0.1.zip`, the backend

## 1. Create the account
1. Go to cloud.oracle.com and sign up for the **Free Tier**.
2. It asks for a card to check you're a real person. Always Free resources are never charged.
3. Pick a **home region** near your players; it can't be changed later.
4. Wait until the account shows as ready (a few minutes, sometimes longer).

## 2. Create the server
Go to **Menu → Compute → Instances → Create instance**.
- **Name:** `battle-nexus`
- **Image:** click *Edit*, then *Change image*, then **Canonical Ubuntu 24.04** (or 22.04).
- **Shape:** click *Change shape*. Either is fine:
  - **Ampere → VM.Standard.A1.Flex** with 1 OCPU and 6 GB memory (roomier). If it says "out of capacity", try the other one or try again later.
  - **AMD → VM.Standard.E2.1.Micro** (always available, 1 GB memory, enough for this).
- **Networking:** keep the defaults (new virtual cloud network, public subnet, **Assign a public IPv4 address: Yes**).
- **SSH keys:** **Generate a key pair for me**, then **Save private key**. Keep that `.key` file; it's how you get into the server.
- Click **Create**.

When the instance shows **Running**, copy its **Public IP address** from the instance page.

## 3. Open the ports in Oracle's firewall
On the instance page, go to **Primary VNIC → Subnet** (click the subnet name), then **Security Lists**, then the **Default Security List**, then **Add Ingress Rules**.

Add one rule:
- **Source CIDR:** `0.0.0.0/0`
- **IP Protocol:** TCP
- **Destination Port Range:** `80,443,8788`

Click **Add Ingress Rules**. Port 22 (SSH) is already open by default.

## 4. Install the backend (one command on your PC)
Open PowerShell in this folder, then run (with your IP and key path):
```powershell
.\install-from-windows.ps1 -Ip 203.0.113.7 -Key C:\Users\you\Downloads\ssh-key-2026-12-09.key
```
If it asks "Are you sure you want to continue connecting", that's normal for a first connection.

After 2–4 minutes it ends with:
```
Battle Nexus backend is up.

  Backend URL for the mod:  https://203-0-113-7.sslip.io
  Admin token:              ...
```

## 5. Send me the two lines
Send me the **Backend URL** and I'll build it into the mod. Keep the **admin token** to yourself; it's only for admin commands such as season rolls.

That's it. To update the server later, run the same command again with a new `backend-*.zip` in this folder. Your data, ratings and admin token are kept.

## If something goes wrong
- **"did not answer yet"**: step 3 is missing or has a typo (the ports must be exactly `80,443,8788`).
- **Upload failed**: check the IP and the key path, and that the instance is Running.
- **Logs**: `ssh -i <key> ubuntu@<ip>`, then `sudo journalctl -u nexus-backend -n 50`.
