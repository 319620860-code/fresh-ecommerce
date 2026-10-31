"""本地 SSL SMTP 接收端（Sink）：用于真实验证 MinimalSmtpClient 的端到端邮件链路。

用途：把演示后端的 email.provider=smtp 指向本服务（127.0.0.1:2525），
走完整 SMTP 对话（220 -> EHLO -> AUTH LOGIN -> MAIL FROM -> RCPT TO -> DATA -> QUIT），
收到的邮件落盘为 received/*.eml，供断言 From/To/Subject/正文。

协议对齐依据（MinimalSmtpClient.java）：
  - 465 式隐式 SSL：连接建立后直接 TLS 握手，再发 220 问候；
  - AUTH LOGIN 三步：334(base64 Username:) -> 客户端 b64 用户名 -> 334(base64 Password:) -> 235；
  - 多行响应以 "250-xxx" 续行、"250 xxx"（第 4 字符为空格）终止；
  - DATA 以单独一行 "." 结束；正文为 base64 编码（Content-Transfer-Encoding: base64）。
"""
import base64
import os
import socket
import ssl
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
RECV_DIR = os.path.join(HERE, "received")
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 2525

_counter = {"n": 0}
_lock = threading.Lock()


def next_index():
    with _lock:
        _counter["n"] += 1
        return _counter["n"]


def b64(s: str) -> bytes:
    return base64.b64encode(s.encode("utf-8"))


def save_mail(mail_from, rcpt_to, data_lines):
    idx = next_index()
    path = os.path.join(RECV_DIR, "mail-%03d.eml" % idx)
    # newline=""：Windows 文本模式会把 \n 翻译成 \r\n，导致写入的 \r\n 变 \r\r\n
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write("X-Sink-MailFrom: %s\r\n" % mail_from)
        f.write("X-Sink-RcptTo: %s\r\n" % rcpt_to)
        for ln in data_lines:
            f.write(ln + "\r\n")
    # 摘要打印，便于实时观察
    headers = {}
    body_b64 = []
    in_body = False
    for ln in data_lines:
        if in_body:
            body_b64.append(ln)
        elif ln == "":
            in_body = True
        elif ":" in ln:
            k, v = ln.split(":", 1)
            headers[k.strip()] = v.strip()
    try:
        body = base64.b64decode("".join(body_b64)).decode("utf-8", "replace")
    except Exception:
        body = "<解码失败>"
    print("[SINK] 收到邮件 #%d -> %s" % (idx, path), flush=True)
    print("[SINK]   From: %s | To: %s" % (mail_from, rcpt_to), flush=True)
    print("[SINK]   Subject(raw): %s" % headers.get("Subject", ""), flush=True)
    print("[SINK]   Body: %s" % body.replace("\n", " / ")[:200], flush=True)
    return path


def handle(conn, addr):
    conn.settimeout(30)
    rf = conn.makefile("rb")
    try:
        conn.sendall(b"220 fresh.local ESMTP SmtpSink ready\r\n")
        mail_from, rcpt_to = None, []
        while True:
            line = rf.readline()
            if not line:
                break
            cmd = line.decode("utf-8", "replace").rstrip("\r\n")
            up = cmd.upper()
            if up.startswith("EHLO") or up.startswith("HELO"):
                conn.sendall(b"250-fresh.local\r\n250-AUTH LOGIN\r\n250 OK\r\n")
            elif up.startswith("AUTH LOGIN"):
                conn.sendall(b"334 " + b64("Username:") + b"\r\n")
                rf.readline()  # 用户名（不校验）
                conn.sendall(b"334 " + b64("Password:") + b"\r\n")
                rf.readline()  # 密码（不校验）
                conn.sendall(b"235 2.7.0 Authentication successful\r\n")
            elif up.startswith("MAIL FROM:"):
                mail_from = cmd[len("MAIL FROM:"):].strip().strip("<>")
                conn.sendall(b"250 2.1.0 Ok\r\n")
            elif up.startswith("RCPT TO:"):
                rcpt_to.append(cmd[len("RCPT TO:"):].strip().strip("<>"))
                conn.sendall(b"250 2.1.5 Ok\r\n")
            elif up.startswith("DATA"):
                conn.sendall(b"354 End data with <CR><LF>.<CR><LF>\r\n")
                data_lines = []
                while True:
                    dl = rf.readline()
                    if not dl:
                        break
                    s = dl.decode("utf-8", "replace").rstrip("\r\n")
                    if s == ".":
                        break
                    data_lines.append(s)
                save_mail(mail_from, ", ".join(rcpt_to), data_lines)
                conn.sendall(b"250 2.0.0 Ok: queued\r\n")
            elif up.startswith("QUIT"):
                conn.sendall(b"221 2.0.0 Bye\r\n")
                break
            elif up.startswith("RSET") or up.startswith("NOOP"):
                conn.sendall(b"250 2.0.0 Ok\r\n")
            else:
                conn.sendall(b"500 5.5.2 Unrecognized command\r\n")
    except Exception as e:  # noqa: BLE001
        print("[SINK] 连接异常（%s）：%s" % (addr, e), flush=True)
    finally:
        try:
            conn.close()
        except OSError:
            pass


def ensure_cert():
    """自签测试证书不入库：缺失时现场用 openssl 生成（只服务 127.0.0.1 回环，非生产凭证）。
    同时导出 sink-trust.p12，供 Java 侧以 trustStore 参数信任本接收端。"""
    key = os.path.join(HERE, "sink-key.pem")
    cert = os.path.join(HERE, "sink-cert.pem")
    p12 = os.path.join(HERE, "sink-trust.p12")
    if not (os.path.exists(key) and os.path.exists(cert)):
        subprocess.check_call(
            ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
             "-keyout", key, "-out", cert, "-days", "1",
             "-subj", "/CN=127.0.0.1",
             "-addext", "subjectAltName=IP:127.0.0.1,DNS:localhost"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if not os.path.exists(p12):
        subprocess.check_call(
            ["openssl", "pkcs12", "-export", "-inkey", key, "-in", cert,
             "-out", p12, "-passout", "pass:sink"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return cert, key


def main():
    os.makedirs(RECV_DIR, exist_ok=True)
    cert, key = ensure_cert()
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert, key)
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", PORT))
    srv.listen(5)
    print("[SINK] SSL SMTP 接收端已启动 127.0.0.1:%d（%s）" % (PORT, time.strftime("%H:%M:%S")), flush=True)
    while True:
        raw, addr = srv.accept()
        try:
            conn = ctx.wrap_socket(raw, server_side=True)
        except Exception as e:  # noqa: BLE001
            print("[SINK] TLS 握手失败（%s）：%s" % (addr, e), flush=True)
            continue
        threading.Thread(target=handle, args=(conn, addr), daemon=True).start()


if __name__ == "__main__":
    main()
