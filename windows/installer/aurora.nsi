; Aurora's Windows installer: per user, so it asks for no administrator rights.
;
;   makensis -DAPP_DIR=<folder with Aurora.exe and engines> -DVERSION=0.1.0 \
;            -DOUT=Aurora-Setup.exe installer/aurora.nsi
;
; The app always lands in the same folder, so a taskbar pin survives updates.
; Settings and playlists live elsewhere (%APPDATA% and %LOCALAPPDATA%\Aurora)
; and are never touched, not even by the uninstaller.

Unicode true
!include MUI2.nsh
!include LogicLib.nsh
!include FileFunc.nsh

!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuroraIPTV"

Name "Aurora"
OutFile "${OUT}"
InstallDir "$LOCALAPPDATA\Programs\Aurora IPTV"
RequestExecutionLevel user
SetCompressor /SOLID lzma
ManifestDPIAware true

VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Aurora IPTV"
VIAddVersionKey "CompanyName" "Aurora IPTV"
VIAddVersionKey "LegalCopyright" "Aurora IPTV"
VIAddVersionKey "FileDescription" "Aurora IPTV setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"

!define MUI_ICON "..\ui\icons\app.ico"
!define MUI_UNICON "..\ui\icons\app.ico"
!define MUI_WELCOMEFINISHPAGE_BITMAP "side.bmp"

!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TITLE "$(DoneTitle)"
!define MUI_FINISHPAGE_TEXT "$(DoneText)"
!define MUI_FINISHPAGE_RUN "$INSTDIR\Aurora.exe"
!define MUI_FINISHPAGE_RUN_TEXT "$(RunNow)"
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

; The one that matches Windows is used; the first is the fallback.
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Portuguese"
!insertmacro MUI_LANGUAGE "PortugueseBR"

LangString DoneTitle ${LANG_ENGLISH} "Aurora is installed"
LangString DoneText ${LANG_ENGLISH} "To keep it on the taskbar: open Aurora, right-click its icon on the taskbar and choose Pin to taskbar."
LangString RunNow ${LANG_ENGLISH} "Open Aurora now"
LangString CloseFirst ${LANG_ENGLISH} "Aurora is open. Close it, then choose Retry."

LangString DoneTitle ${LANG_PORTUGUESE} "O Aurora está instalado"
LangString DoneText ${LANG_PORTUGUESE} "Para o ter sempre na barra de tarefas: abra o Aurora, clique com o botão direito no ícone dele na barra de tarefas e escolha Afixar na barra de tarefas."
LangString RunNow ${LANG_PORTUGUESE} "Abrir o Aurora agora"
LangString CloseFirst ${LANG_PORTUGUESE} "O Aurora está aberto. Feche-o e escolha Repetir."

LangString DoneTitle ${LANG_PORTUGUESEBR} "O Aurora está instalado"
LangString DoneText ${LANG_PORTUGUESEBR} "Para deixá-lo sempre na barra de tarefas: abra o Aurora, clique com o botão direito no ícone dele na barra de tarefas e escolha Fixar na barra de tarefas."
LangString RunNow ${LANG_PORTUGUESEBR} "Abrir o Aurora agora"
LangString CloseFirst ${LANG_PORTUGUESEBR} "O Aurora está aberto. Feche-o e escolha Repetir."

; Windows won't let a running exe be opened for writing.
!macro WaitUntilClosed
  ${DoWhile} ${FileExists} "$INSTDIR\Aurora.exe"
    ClearErrors
    FileOpen $0 "$INSTDIR\Aurora.exe" a
    ${IfNot} ${Errors}
      FileClose $0
      ${ExitDo}
    ${EndIf}
    MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "$(CloseFirst)" /SD IDCANCEL IDRETRY +2
    Abort
  ${Loop}
!macroend

Section
  !insertmacro WaitUntilClosed
  SetOutPath "$INSTDIR"
  ; Leaves no engine files from an older version behind.
  RMDir /r "$INSTDIR\engines"
  File "${APP_DIR}\Aurora.exe"
  File "${APP_DIR}\Manrope-OFL.txt"
  File "${APP_DIR}\README.md"
  File /r "${APP_DIR}\engines"
  WriteUninstaller "$INSTDIR\Uninstall.exe"

  CreateShortcut "$SMPROGRAMS\Aurora.lnk" "$INSTDIR\Aurora.exe"
  CreateShortcut "$DESKTOP\Aurora.lnk" "$INSTDIR\Aurora.exe"

  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "Aurora IPTV"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "Publisher" "Aurora IPTV"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\Aurora.exe"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKCU "${UNINSTALL_KEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "EstimatedSize" $0
SectionEnd

Section Uninstall
  !insertmacro WaitUntilClosed
  Delete "$SMPROGRAMS\Aurora.lnk"
  Delete "$DESKTOP\Aurora.lnk"
  RMDir /r "$INSTDIR\engines"
  Delete "$INSTDIR\Aurora.exe"
  Delete "$INSTDIR\Manrope-OFL.txt"
  Delete "$INSTDIR\README.md"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "${UNINSTALL_KEY}"
SectionEnd
