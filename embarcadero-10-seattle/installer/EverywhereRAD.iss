; SPDX-License-Identifier: MIT
; Instalador do Connect EveryWhere para RAD Studio 10 Seattle (BDS 17.0, Win32).
; Compile com scripts\build-installer.ps1.

#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif
#ifndef BuildDir
  #define BuildDir "..\build\Win32"
#endif
#ifndef OutputDir
  #define OutputDir "..\build\artifacts"
#endif

#define AppName "Connect EveryWhere"
#define BdsVersion "17.0"
#define KnownPackagesKey "Software\Embarcadero\BDS\" + BdsVersion + "\Known Packages"

[Setup]
AppId={{6F2B7C1E-3D4A-4E8B-9C51-0A7E2D9F4B63}
AppName={#AppName} for RAD Studio 10 Seattle
AppVersion={#AppVersion}
AppPublisher=TOTVS
VersionInfoVersion={#AppVersion}
VersionInfoProductName={#AppName}
DefaultDirName={localappdata}\Programs\ConnectEveryWhere\RADStudio\{#BdsVersion}
DisableDirPage=no
DisableProgramGroupPage=yes
SetupLogging=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x86compatible
OutputDir={#OutputDir}
OutputBaseFilename=ConnectEveryWhere-RADStudio-10-Seattle-Setup-{#AppVersion}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
UninstallDisplayName={#AppName} for RAD Studio 10 Seattle
#ifdef SetupIcon
SetupIconFile={#SetupIcon}
UninstallDisplayIcon={app}\EverywhereRAD.bpl
#endif

[Languages]
Name: "ptbr"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"
Name: "en"; MessagesFile: "compiler:Default.isl"

[Files]
Source: "{#BuildDir}\EverywhereRAD.bpl"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#BuildDir}\WebView2Loader.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\README.md"; DestDir: "{app}"; Flags: ignoreversion

[Registry]
Root: HKCU; Subkey: "{#KnownPackagesKey}"; ValueType: string; ValueName: "{app}\EverywhereRAD.bpl"; ValueData: "{#AppName}"; Flags: uninsdeletevalue

[Code]
const
  WebView2ClientKey = 'SOFTWARE\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}';

function IsBdsRunning: Boolean;
var
  Locator, Service, Processes: Variant;
begin
  Result := False;
  try
    Locator := CreateOleObject('WbemScripting.SWbemLocator');
    Service := Locator.ConnectServer('.', 'root\CIMV2');
    Processes := Service.ExecQuery('SELECT ProcessId FROM Win32_Process WHERE Name = ''bds.exe''');
    Result := Processes.Count > 0;
  except
    Result := False;
  end;
end;

function IsWebView2Installed: Boolean;
var
  Version: String;
begin
  Result :=
    (RegQueryStringValue(HKLM32, WebView2ClientKey, 'pv', Version) and (Version <> '') and (Version <> '0.0.0.0')) or
    (RegQueryStringValue(HKCU, WebView2ClientKey, 'pv', Version) and (Version <> '') and (Version <> '0.0.0.0'));
end;

function InitializeSetup: Boolean;
begin
  Result := True;

  while IsBdsRunning do
  begin
    if SuppressibleMsgBox('Feche todas as instancias do RAD Studio antes de continuar.', mbError, MB_RETRYCANCEL, IDCANCEL) = IDCANCEL then
    begin
      Result := False;
      Exit;
    end;
  end;

  if not RegKeyExists(HKCU, '{#KnownPackagesKey}') then
  begin
    if SuppressibleMsgBox('RAD Studio 10 Seattle (BDS {#BdsVersion}) nao foi encontrado para o usuario atual.' + #13#10 +
              'Deseja instalar mesmo assim?', mbConfirmation, MB_YESNO, IDYES) = IDNO then
    begin
      Result := False;
      Exit;
    end;
  end;

  if not IsWebView2Installed then
    SuppressibleMsgBox('O Microsoft Edge WebView2 Runtime nao foi encontrado.' + #13#10 +
           'Instale-o para que o painel do Connect EveryWhere seja exibido.', mbInformation, MB_OK, IDOK);
end;

function InitializeUninstall: Boolean;
begin
  Result := True;
  while IsBdsRunning do
  begin
    if SuppressibleMsgBox('Feche todas as instancias do RAD Studio antes de desinstalar.', mbError, MB_RETRYCANCEL, IDCANCEL) = IDCANCEL then
    begin
      Result := False;
      Exit;
    end;
  end;
end;
