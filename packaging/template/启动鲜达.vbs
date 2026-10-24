' 静默入口：以隐藏窗口重新运行 demo.bat（携带 __hidden__ 标记，跳过再次自我隐藏）
Set fso = CreateObject("Scripting.FileSystemObject")
Set ws = CreateObject("WScript.Shell")
d = fso.GetParentFolderName(WScript.ScriptFullName)
ws.CurrentDirectory = d
ws.Run "cmd /c """ & d & "\demo.bat"" __hidden__", 0, False
