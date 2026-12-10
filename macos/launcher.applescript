on run
    set choiceList to {"启动主系统", "启动 EPC H5", "停止 EPC 服务", "初始化独立 PostgreSQL"}
    set choices to choose from list choiceList with title "嘴欠叔叔搞备件 EPC" with prompt "选择操作" default items {"启动主系统"}
    if choices is false then return
    set actionName to item 1 of choices
    if actionName is "启动主系统" then
        set argument to "start-main"
    else if actionName is "启动 EPC H5" then
        set argument to "start-h5"
    else if actionName is "停止 EPC 服务" then
        set argument to "stop-all"
    else
        set argument to "setup"
    end if
    set appPath to POSIX path of (path to me)
    set resources to appPath & "Contents/Resources/"
    set scriptPath to resources & "macos/service.sh"
    set jarPath to resources & "epc-java-0.1.0-SNAPSHOT.jar"
    try
        do shell script "/usr/bin/env PLANNING_JAVA_JAR=" & quoted form of jarPath & " /bin/bash " & quoted form of scriptPath & " " & argument
        if argument is "setup" or argument is "stop-all" then display dialog "操作完成。" buttons {"确定"} default button 1
    on error errorText
        display alert "EPC 操作失败" message errorText as warning
    end try
end run
