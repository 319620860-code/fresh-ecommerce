' 静默启动后端：不经过 cmd（隐藏启动时 cmd 的输入重定向会报「不支持输入重定向」），
' 由 PowerShell Start-Process 直接拉起 java，窗口隐藏，stdout/stderr 落盘到 logs\。
' 环境变量（DB_URL / SERVER_PORT 等）由 wscript 继承自 demo.bat，再被 java 继承。
Set fso = CreateObject("Scripting.FileSystemObject")
Set ws = CreateObject("WScript.Shell")
d = fso.GetParentFolderName(WScript.ScriptFullName)
ws.CurrentDirectory = d
If Not fso.FolderExists(d & "\logs") Then fso.CreateFolder(d & "\logs")

logFile = d & "\logs\backend.log"
errFile = d & "\logs\backend.err"
ps = "Start-Process -FilePath 'java' -ArgumentList '-jar','app\fresh-ecommerce.jar' " & _
     "-WorkingDirectory '" & d & "' -WindowStyle Hidden " & _
     "-RedirectStandardOutput '" & logFile & "' -RedirectStandardError '" & errFile & "'"
ws.Run "powershell -NoProfile -ExecutionPolicy Bypass -Command """ & ps & """", 0, False
