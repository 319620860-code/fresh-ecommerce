' 静默启动后端：隐藏窗口启动 java（继承调用方的 DB_URL 等环境变量），输出重定向到 logs\backend.log
Set fso = CreateObject("Scripting.FileSystemObject")
Set ws = CreateObject("WScript.Shell")
d = fso.GetParentFolderName(WScript.ScriptFullName)
ws.CurrentDirectory = d
ws.Run "cmd /c java -jar app\fresh-ecommerce.jar > logs\backend.log 2>&1", 0, False
