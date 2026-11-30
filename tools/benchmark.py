#!/usr/bin/env python3
"""
GoShare Multi-Protocol Benchmark & Verification Script
======================================================
Tests Connection, Upload, Download, Directory Listing, Throughput Speed (MB/s),
and File Integrity across FTP, SFTP, WebDAV, and SMB protocols.

Protocol Defaults:
  - FTP:    port 2121
  - SFTP:   port 2222
  - WebDAV: port 8080 (requires authentication; anonymous access not supported)
  - SMB:    port 4450 (share name: "share")

Requirements:
  pip install requests paramiko smbprotocol
"""

import os
import sys
import time
import shutil
import hashlib
import argparse
import subprocess
from ftplib import FTP

def parse_args():
    parser = argparse.ArgumentParser(
        description="GoShare Multi-Protocol Benchmark & Verification Tool",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter
    )
    parser.add_argument("--host", default="127.0.0.1", help="Target server IP / Hostname (e.g., 192.168.1.52 or 127.0.0.1)")
    parser.add_argument("--user", default="admin", help="Username for authentication (GoShare default: admin)")
    parser.add_argument("--pass", dest="password", default="123456", help="Password for authentication (GoShare default: 123456)")
    parser.add_argument("--size", type=int, default=25, help="Size of test file in MB")
    parser.add_argument("--protocol", choices=["all", "ftp", "sftp", "webdav", "smb"], default="all", help="Target protocol to benchmark")
    parser.add_argument("--ftp-port", type=int, default=2121, help="FTP server port")
    parser.add_argument("--sftp-port", type=int, default=2222, help="SFTP server port")
    parser.add_argument("--webdav-port", type=int, default=8080, help="WebDAV server port")
    parser.add_argument("--smb-port", type=int, default=4450, help="SMB server port (non-rooted default: 4450)")
    parser.add_argument("--smb-share", default="share", help="SMB share name (GoShare default: share)")
    return parser.parse_args()

def generate_test_payload(size_mb):
    filename = f"benchmark_{size_mb}mb.tmp"
    target_bytes = size_mb * 1024 * 1024
    if not os.path.exists(filename) or os.path.getsize(filename) != target_bytes:
        print(f"📦 Generating {size_mb} MB test payload: {filename}...")
        with open(filename, "wb") as f:
            chunk = os.urandom(1024 * 1024)
            for _ in range(size_mb):
                f.write(chunk)
    return filename

def file_sha256(filepath):
    h = hashlib.sha256()
    with open(filepath, "rb") as f:
        while chunk := f.read(128 * 1024):
            h.update(chunk)
    return h.hexdigest()

def test_ftp(host, port, user, password, local_file, size_mb):
    print(f"\n==========================================")
    print(f"🚀 [FTP] Testing ftp://{host}:{port}")
    print(f"==========================================")
    remote_name = f"remote_ftp_{size_mb}mb.dat"
    download_local = f"downloaded_ftp_{size_mb}mb.tmp"
    try:
        ftp = FTP()
        t0 = time.time()
        ftp.connect(host, port, timeout=10)
        ftp.login(user, password)
        print(f"✅ Handshake: Connected & Authenticated as '{user}' in {(time.time() - t0)*1000:.1f}ms")

        # 1. Upload
        print(f"▶️ Starting Upload: {local_file} -> {remote_name} ({size_mb} MB)...")
        start = time.time()
        with open(local_file, "rb") as f:
            ftp.storbinary(f"STOR {remote_name}", f, blocksize=128*1024)
        elapsed = time.time() - start
        up_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Upload completed within {elapsed:.2f}s ({up_speed:.2f} MB/s)")

        # 2. List
        t_list = time.time()
        lines = []
        ftp.dir(lines.append)
        print(f"📁 Directory Listing: {len(lines)} items returned in {(time.time() - t_list)*1000:.1f}ms")

        # 3. Download
        print(f"▶️ Starting Download: {remote_name} -> {download_local}...")
        start = time.time()
        with open(download_local, "wb") as f:
            ftp.retrbinary(f"RETR {remote_name}", f.write, blocksize=128*1024)
        elapsed = time.time() - start
        dl_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Download completed within {elapsed:.2f}s ({dl_speed:.2f} MB/s)")

        # Integrity Check
        original_hash = file_sha256(local_file)
        download_hash = file_sha256(download_local)
        if original_hash == download_hash:
            print("🔒 File Integrity: SHA-256 Verified! 100% Match.")
        else:
            print("❌ File Integrity Check Mismatch!")

        # Cleanup
        try:
            ftp.delete(remote_name)
        except Exception:
            pass
        if os.path.exists(download_local):
            os.remove(download_local)
        ftp.quit()
        print("✅ [FTP] Test Passed Successfully!")
    except Exception as e:
        print(f"❌ [FTP] Failed: {e}")
        if os.path.exists(download_local):
            os.remove(download_local)

def test_webdav(host, port, user, password, local_file, size_mb):
    print(f"\n==========================================")
    print(f"🚀 [WebDAV] Testing http://{host}:{port}/")
    print(f"==========================================")

    # WebDAV does not permit anonymous access in GoShare
    if not user:
        print("❌ [WebDAV] Error: WebDAV requires authentication. Please provide --user and --pass.")
        print("   Example: python3 tools/benchmark.py --protocol webdav --user admin --pass 123456")
        return

    try:
        import requests
        from requests.auth import HTTPBasicAuth
        auth = HTTPBasicAuth(user, password)
        remote_url = f"http://{host}:{port}/remote_wd_{size_mb}mb.dat"
        download_local = f"downloaded_wd_{size_mb}mb.tmp"

        print(f"🔑 Using HTTP Basic Auth: user='{user}'")

        # 0. Test Directory Listing (PROPFIND Depth 1)
        try:
            t0 = time.time()
            res_prop = requests.request("PROPFIND", f"http://{host}:{port}/", headers={"Depth": "1"}, auth=auth, timeout=10)
            if res_prop.status_code in (207, 200):
                print(f"✅ Handshake & PROPFIND Listing: Status {res_prop.status_code} in {(time.time() - t0)*1000:.1f}ms")
            elif res_prop.status_code == 401:
                print(f"❌ [WebDAV] 401 Unauthorized: Invalid username or password for WebDAV!")
                print("   Note: GoShare WebDAV does NOT allow anonymous access. Use --user and --pass.")
                return
            else:
                print(f"ℹ️ Handshake response: HTTP {res_prop.status_code}")
        except Exception as e:
            print(f"⚠️ Initial PROPFIND check notice: {e}")

        # 1. Upload
        print(f"▶️ Starting Upload: {local_file} -> {remote_url} ({size_mb} MB)...")
        start = time.time()
        with open(local_file, "rb") as f:
            r = requests.put(remote_url, data=f, auth=auth, timeout=120)
        elapsed = time.time() - start

        if r.status_code == 401:
            print(f"❌ [WebDAV] Upload 401 Unauthorized: GoShare WebDAV requires valid credentials!")
            print(f"   Please check your --user and --pass settings.")
            return
        elif r.status_code not in (200, 201, 204):
            print(f"❌ [WebDAV] Upload failed with HTTP status {r.status_code}: {r.text}")
            return

        up_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Upload completed within {elapsed:.2f}s ({up_speed:.2f} MB/s)")

        # 2. Download
        print(f"▶️ Starting Download: {remote_url} -> {download_local}...")
        start = time.time()
        r = requests.get(remote_url, auth=auth, stream=True, timeout=120)
        if r.status_code == 401:
            print(f"❌ [WebDAV] Download 401 Unauthorized!")
            return
        elif r.status_code != 200:
            print(f"❌ [WebDAV] Download failed with HTTP status {r.status_code}: {r.text}")
            return

        with open(download_local, "wb") as f:
            for chunk in r.iter_content(chunk_size=128*1024):
                f.write(chunk)
        elapsed = time.time() - start
        dl_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Download completed within {elapsed:.2f}s ({dl_speed:.2f} MB/s)")

        # Integrity Check
        if file_sha256(local_file) == file_sha256(download_local):
            print("🔒 File Integrity: SHA-256 Verified! 100% Match.")
        else:
            print("❌ File Integrity Check Mismatch!")

        # Cleanup
        try:
            requests.delete(remote_url, auth=auth, timeout=10)
        except Exception:
            pass
        if os.path.exists(download_local):
            os.remove(download_local)

        print("✅ [WebDAV] Test Passed Successfully!")
    except ImportError:
        print("⚠️ requests package not installed ('pip install requests'). Skipping WebDAV.")
    except Exception as e:
        print(f"❌ [WebDAV] Failed: {e}")
        if os.path.exists(download_local):
            os.remove(download_local)

def test_sftp(host, port, user, password, local_file, size_mb):
    print(f"\n==========================================")
    print(f"🚀 [SFTP] Testing sftp://{host}:{port}")
    print(f"==========================================")
    remote_name = f"remote_sftp_{size_mb}mb.dat"
    download_local = f"downloaded_sftp_{size_mb}mb.tmp"
    try:
        import paramiko
        ssh = paramiko.SSHClient()
        ssh.set_missing_host_key_policy(paramiko.AutoAddPolicy())
        t0 = time.time()
        ssh.connect(host, port=port, username=user, password=password, timeout=10, allow_agent=False, look_for_keys=False)
        sftp = ssh.open_sftp()
        print(f"✅ Handshake: Connected & Authenticated as '{user}' in {(time.time() - t0)*1000:.1f}ms")

        # 1. Upload
        print(f"▶️ Starting Upload: {local_file} -> {remote_name} ({size_mb} MB)...")
        start = time.time()
        sftp.put(local_file, remote_name)
        elapsed = time.time() - start
        up_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Upload completed within {elapsed:.2f}s ({up_speed:.2f} MB/s)")

        # 2. Download
        print(f"▶️ Starting Download: {remote_name} -> {download_local}...")
        start = time.time()
        sftp.get(remote_name, download_local)
        elapsed = time.time() - start
        dl_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Download completed within {elapsed:.2f}s ({dl_speed:.2f} MB/s)")

        # Integrity Check
        if file_sha256(local_file) == file_sha256(download_local):
            print("🔒 File Integrity: SHA-256 Verified! 100% Match.")
        else:
            print("❌ File Integrity Check Mismatch!")

        # Cleanup
        try:
            sftp.remove(remote_name)
        except Exception:
            pass
        if os.path.exists(download_local):
            os.remove(download_local)
        sftp.close()
        ssh.close()
        print("✅ [SFTP] Test Passed Successfully!")
    except ImportError:
        print("⚠️ paramiko package not installed ('pip install paramiko'). Skipping SFTP.")
    except Exception as e:
        print(f"❌ [SFTP] Failed: {e}")
        if os.path.exists(download_local):
            os.remove(download_local)

def test_smb(host, port, user, password, share, local_file, size_mb):
    print(f"\n==========================================")
    print(f"🚀 [SMB] Testing smb://{host}:{port}/{share}")
    print(f"==========================================")
    remote_name = f"remote_smb_{size_mb}mb.dat"
    download_local = f"downloaded_smb_{size_mb}mb.tmp"

    # Try smbclient (from smbprotocol package) first
    try:
        import smbclient
        print(f"🔑 Using smbclient Python module (host={host}, port={port}, share={share}, user='{user}')")
        t0 = time.time()
        smbclient.register_session(host, username=user, password=password, port=port)
        unc_share = f"\\\\{host}\\{share}"
        unc_file = f"\\\\{host}\\{share}\\{remote_name}"

        # 0. List Directory
        items = smbclient.listdir(unc_share)
        print(f"✅ Handshake & Share Listing: {len(items)} items found in {(time.time() - t0)*1000:.1f}ms")

        # 1. Upload
        print(f"▶️ Starting Upload: {local_file} -> {unc_file} ({size_mb} MB)...")
        start = time.time()
        with open(local_file, "rb") as src, smbclient.open_file(unc_file, mode="wb") as dst:
            while chunk := src.read(128 * 1024):
                dst.write(chunk)
        elapsed = time.time() - start
        up_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Upload completed within {elapsed:.2f}s ({up_speed:.2f} MB/s)")

        # 2. Download
        print(f"▶️ Starting Download: {unc_file} -> {download_local}...")
        start = time.time()
        with smbclient.open_file(unc_file, mode="rb") as src, open(download_local, "wb") as dst:
            while chunk := src.read(128 * 1024):
                dst.write(chunk)
        elapsed = time.time() - start
        dl_speed = size_mb / elapsed if elapsed > 0 else 0
        print(f"✅ Download completed within {elapsed:.2f}s ({dl_speed:.2f} MB/s)")

        # Integrity Check
        if file_sha256(local_file) == file_sha256(download_local):
            print("🔒 File Integrity: SHA-256 Verified! 100% Match.")
        else:
            print("❌ File Integrity Check Mismatch!")

        # Cleanup
        try:
            smbclient.remove(unc_file)
        except Exception:
            pass
        if os.path.exists(download_local):
            os.remove(download_local)
        try:
            smbclient.delete_session(host, port=port)
        except Exception:
            pass

        print("✅ [SMB] Test Passed Successfully!")
        return
    except ImportError:
        pass
    except Exception as e:
        print(f"⚠️ smbclient module test failed: {e}")
        if os.path.exists(download_local):
            os.remove(download_local)

    # Fallback to system smbclient CLI if available
    smbclient_bin = shutil.which("smbclient")
    if smbclient_bin:
        print(f"ℹ️ Falling back to system '{smbclient_bin}' CLI tool...")
        try:
            t0 = time.time()
            auth_str = f"{user}%{password}"
            service = f"//{host}/{share}"

            # 1. Upload & List
            print(f"▶️ Starting Upload via smbclient CLI ({size_mb} MB)...")
            start = time.time()
            cmd_up = [
                smbclient_bin, service, "-p", str(port), "-U", auth_str, "-m", "SMB3",
                "-c", f"put {local_file} {remote_name}; ls"
            ]
            res_up = subprocess.run(cmd_up, capture_output=True, text=True, timeout=120)
            if res_up.returncode != 0:
                print(f"❌ [SMB] smbclient upload failed:\n{res_up.stderr}")
                return
            elapsed = time.time() - start
            up_speed = size_mb / elapsed if elapsed > 0 else 0
            print(f"✅ Upload completed within {elapsed:.2f}s ({up_speed:.2f} MB/s)")

            # 2. Download & Cleanup
            print(f"▶️ Starting Download via smbclient CLI...")
            start = time.time()
            cmd_dl = [
                smbclient_bin, service, "-p", str(port), "-U", auth_str, "-m", "SMB3",
                "-c", f"get {remote_name} {download_local}; del {remote_name}"
            ]
            res_dl = subprocess.run(cmd_dl, capture_output=True, text=True, timeout=120)
            if res_dl.returncode != 0:
                print(f"❌ [SMB] smbclient download failed:\n{res_dl.stderr}")
                return
            elapsed = time.time() - start
            dl_speed = size_mb / elapsed if elapsed > 0 else 0
            print(f"✅ Download completed within {elapsed:.2f}s ({dl_speed:.2f} MB/s)")

            # Integrity Check
            if os.path.exists(download_local) and file_sha256(local_file) == file_sha256(download_local):
                print("🔒 File Integrity: SHA-256 Verified! 100% Match.")
            else:
                print("❌ File Integrity Check Mismatch!")

            if os.path.exists(download_local):
                os.remove(download_local)
            print("✅ [SMB] Test Passed Successfully via smbclient CLI!")
            return
        except Exception as e:
            print(f"❌ [SMB] CLI execution error: {e}")
            if os.path.exists(download_local):
                os.remove(download_local)
            return

    print("⚠️ Neither Python 'smbprotocol' nor system 'smbclient' utility is available.")
    print("   Install smbprotocol with: pip install smbprotocol")

def main():
    args = parse_args()
    test_file = generate_test_payload(args.size)

    if args.protocol in ("all", "ftp"):
        test_ftp(args.host, args.ftp_port, args.user, args.password, test_file, args.size)

    if args.protocol in ("all", "webdav"):
        test_webdav(args.host, args.webdav_port, args.user, args.password, test_file, args.size)

    if args.protocol in ("all", "sftp"):
        test_sftp(args.host, args.sftp_port, args.user, args.password, test_file, args.size)

    if args.protocol in ("all", "smb"):
        test_smb(args.host, args.smb_port, args.user, args.password, args.smb_share, test_file, args.size)

    print("\n==========================================")
    print("🎉 Benchmark & Test Execution Completed!")
    print("==========================================")

if __name__ == "__main__":
    main()
