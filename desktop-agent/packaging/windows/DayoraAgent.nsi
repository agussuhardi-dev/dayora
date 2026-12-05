Unicode true
Name "Dayora Agent"
OutFile "${OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\Dayora Agent"
RequestExecutionLevel user
SetCompressor /SOLID lzma
ShowInstDetails show
Page directory
Page instfiles
UninstPage uninstConfirm
UninstPage instfiles

!include "x64.nsh"
Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Dayora Agent requires 64-bit Windows."
    Abort
  ${EndIf}
FunctionEnd

Section "Install"
  SetShellVarContext current
  SetOutPath "$INSTDIR"
  File "/oname=dayora-agent.exe" "${BINARY}"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\Dayora Agent.lnk" "$INSTDIR\dayora-agent.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DayoraAgent" "DisplayName" "Dayora Agent"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DayoraAgent" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DayoraAgent" "DisplayVersion" "0.1.0"
SectionEnd

Section "Uninstall"
  SetShellVarContext current
  Delete "$SMPROGRAMS\Dayora Agent.lnk"
  Delete "$INSTDIR\dayora-agent.exe"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DayoraAgent"
SectionEnd
