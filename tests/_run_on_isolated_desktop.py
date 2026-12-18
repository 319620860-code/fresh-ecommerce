# -*- coding: utf-8 -*-
"""在独立 Windows 桌面上运行命令（如回归测试 / Playwright），避免任何窗口抢用户前台焦点。

用法:
    python tests/_run_on_isolated_desktop.py <log_file> <command> [args...]

用 CreateProcessW 显式把 lpDesktop 设为一个新建（非活动）桌面；子进程内再派生的
浏览器/Java 进程都继承该桌面，窗口不会出现在用户桌面，也不会抢占前台。
输出（stdout+stderr）写到 log_file。
"""
import ctypes
import ctypes.wintypes as wt
import os
import subprocess
import sys

k32 = ctypes.WinDLL("kernel32", use_last_error=True)
u32 = ctypes.WinDLL("user32", use_last_error=True)

u32.CreateDesktopW.argtypes = [wt.LPCWSTR, wt.LPCWSTR, ctypes.c_void_p, wt.DWORD, wt.DWORD, ctypes.c_void_p]
u32.CreateDesktopW.restype = wt.HANDLE
u32.CloseDesktop.argtypes = [wt.HANDLE]
k32.CreateFileW.restype = wt.HANDLE
k32.CreateFileW.argtypes = [wt.LPCWSTR, wt.DWORD, wt.DWORD, ctypes.c_void_p, wt.DWORD, wt.DWORD, wt.HANDLE]
class SECURITY_ATTRIBUTES(ctypes.Structure):
    _fields_ = [("nLength", wt.DWORD), ("lpSecurityDescriptor", ctypes.c_void_p), ("bInheritHandle", wt.BOOL)]


k32.CreateProcessW.restype = wt.BOOL
k32.CreateProcessW.argtypes = [wt.LPCWSTR, wt.LPWSTR, ctypes.c_void_p, ctypes.c_void_p, wt.BOOL,
                               wt.DWORD, ctypes.c_void_p, wt.LPCWSTR,
                               ctypes.c_void_p, ctypes.c_void_p]
k32.WaitForSingleObject.argtypes = [wt.HANDLE, wt.DWORD]
k32.GetExitCodeProcess.argtypes = [wt.HANDLE, ctypes.POINTER(wt.DWORD)]
k32.CloseHandle.argtypes = [wt.HANDLE]

DESKTOP_ALL = 0x000F01FF
STARTF_USESTDHANDLES = 0x00000100
CREATE_NO_WINDOW = 0x08000000
GENERIC_WRITE = 0x40000000
CREATE_ALWAYS = 2
FILE_ATTRIBUTE_NORMAL = 0x80
INVALID_HANDLE_VALUE = wt.HANDLE(-1).value


class STARTUPINFOW(ctypes.Structure):
    _fields_ = [
        ("cb", wt.DWORD), ("lpReserved", wt.LPWSTR), ("lpDesktop", wt.LPWSTR), ("lpTitle", wt.LPWSTR),
        ("dwX", wt.DWORD), ("dwY", wt.DWORD), ("dwXSize", wt.DWORD), ("dwYSize", wt.DWORD),
        ("dwXCountChars", wt.DWORD), ("dwYCountChars", wt.DWORD), ("dwFillAttribute", wt.DWORD),
        ("dwFlags", wt.DWORD), ("wShowWindow", wt.WORD), ("cbReserved2", wt.WORD),
        ("lpReserved2", ctypes.c_void_p),
        ("hStdInput", wt.HANDLE), ("hStdOutput", wt.HANDLE), ("hStdError", wt.HANDLE),
    ]


class PROCESS_INFORMATION(ctypes.Structure):
    _fields_ = [("hProcess", wt.HANDLE), ("hThread", wt.HANDLE),
                ("dwProcessId", wt.DWORD), ("dwThreadId", wt.DWORD)]


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    log_file = os.path.abspath(sys.argv[1])
    argv = sys.argv[2:]
    cmdline = subprocess.list2cmdline(argv)

    desk_name = "WBBgTest%d" % os.getpid()
    hdesk = u32.CreateDesktopW(desk_name, None, None, 0, DESKTOP_ALL, None)
    if not hdesk:
        err = ctypes.get_last_error()
        print("[isolated-desktop] CreateDesktop 失败 err=%s，直接在当前桌面运行" % err)
        return subprocess.call(argv)

    sa = SECURITY_ATTRIBUTES()
    sa.nLength = ctypes.sizeof(SECURITY_ATTRIBUTES)
    sa.bInheritHandle = True
    hlog = k32.CreateFileW(log_file, GENERIC_WRITE, 3, ctypes.byref(sa), CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, None)
    if hlog == INVALID_HANDLE_VALUE:
        print("[isolated-desktop] 无法创建日志文件 %s" % log_file)
        u32.CloseDesktop(hdesk)
        return 2

    si = STARTUPINFOW()
    si.cb = ctypes.sizeof(STARTUPINFOW)
    si.lpDesktop = desk_name
    si.dwFlags = STARTF_USESTDHANDLES
    si.hStdInput = None
    si.hStdOutput = hlog
    si.hStdError = hlog

    pi = PROCESS_INFORMATION()
    buf = ctypes.create_unicode_buffer(cmdline)
    ok = k32.CreateProcessW(None, buf, None, None, True, CREATE_NO_WINDOW, None, None,
                            ctypes.byref(si), ctypes.byref(pi))
    if not ok:
        err = ctypes.get_last_error()
        print("[isolated-desktop] CreateProcess 失败 err=%s" % err)
        k32.CloseHandle(hlog)
        u32.CloseDesktop(hdesk)
        return 2

    k32.WaitForSingleObject(pi.hProcess, 0xFFFFFFFF)
    code = wt.DWORD(0)
    k32.GetExitCodeProcess(pi.hProcess, ctypes.byref(code))
    k32.CloseHandle(pi.hProcess)
    k32.CloseHandle(pi.hThread)
    k32.CloseHandle(hlog)
    u32.CloseDesktop(hdesk)
    print("[isolated-desktop] exit=%d log=%s" % (code.value, log_file))
    return code.value


if __name__ == "__main__":
    sys.exit(main())
