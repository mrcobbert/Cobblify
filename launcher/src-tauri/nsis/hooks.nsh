; Tauri NSIS installer hooks (bundle.windows.nsis.installerHooks).
;
; An upgrade install copies the new bundle over the old one but never removes files the
; previous version shipped, so `resources\` ends up holding two versions of every jar.
; resources.rs deliberately refuses to run with a jar the manifest does not declare
; (reject_unexpected_jars), which turned every 0.9.9 -> 0.10.0 -> 0.10.1 upgrade into
; "This copy is incomplete". The installer owns that directory: clear it before the new
; files land. On a fresh install the directory does not exist and this is a no-op.
!macro NSIS_HOOK_PREINSTALL
  RMDir /r "$INSTDIR\resources"
!macroend

; Explorer caches the exe's icon for the Start menu, desktop and taskbar shortcuts, and an update keeps
; the exe path, so a new app icon never showed after updating (0.18.1). SHCNE_ASSOCCHANGED with
; SHCNF_FLUSH makes Explorer drop its cached icons; the template only sends it for file associations.
!macro NSIS_HOOK_POSTINSTALL
  System::Call "shell32::SHChangeNotify(i,i,i,i) (0x08000000, 0x1000, 0, 0)" ; the call FileAssociation.nsh makes
!macroend
