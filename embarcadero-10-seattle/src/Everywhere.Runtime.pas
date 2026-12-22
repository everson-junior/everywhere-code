unit Everywhere.Runtime;

interface

uses
  Winapi.Windows, System.SysUtils;

type
  THarnessState = (hsStopped, hsStarting, hsRunning, hsInstalling, hsError);

  // All methods and callbacks belong to the UI thread. Call Poll from TTimer.
  // The runtime never persists credentials or ActiveUrl (which contains a token).
  THarnessRuntime = class
  private
    FState: THarnessState;
    FActiveUrl: string;
    FLastError: string;
    FOnLog: TProc<string>;
    FProcess, FJob, FReadPipe: THandle;
    FStartedAt: UInt64;
    FPending: TBytes;
    FDroppingLine, FPolling: Boolean;
    FLogCount: Integer;
    FStartAfterInstall: Boolean;
    FAllowInstall, FScriptRunning, FVerifyScript: Boolean;
    FAvailabilityProbe: THarnessRuntime;
    FAvailabilityKnown, FInstalled, FStartAfterCheck, FInstallAfterCheck: Boolean;
    FLaunchDirectory, FLaunchArguments, FInstalledLauncher: string;
    procedure PollAvailability;
    procedure StartResolved;
    procedure BeginOnlineInstall;
    procedure ReleaseProcess;
    procedure Fail(const Message: string);
    procedure Log(const Message: string);
    procedure Consume(const Buffer; Count: Cardinal);
    procedure FinishLine;
    procedure Launch(const Executable, Arguments, Directory: string;
      NewState: THarnessState);
  public
    constructor Create;
    destructor Destroy; override;
    procedure Start(const Workspace, Executable, Profile: string; Port: Integer; AllowInstall: Boolean = True);
    procedure StartDebug(const ProjectPath, Profile: string; Port: Integer);
    procedure Stop;
    procedure Install(const Script: string = '');
    procedure CheckAvailability;
    procedure Poll;
    property AvailabilityKnown: Boolean read FAvailabilityKnown;
    property IsInstalled: Boolean read FInstalled;
    property ActiveUrl: string read FActiveUrl;
    property State: THarnessState read FState;
    property LastError: string read FLastError;
    property OnLog: TProc<string> read FOnLog write FOnLog;
  end;

implementation

uses
  System.Classes, System.StrUtils, System.JSON, System.IOUtils, Everywhere.Protocol;

const
  InstallTimeoutMs = 15 * 60 * 1000;
  MaxLineBytes = 8192;
  MaxLogLines = 1000;
  PollByteBudget = 65536;
  ExtendedStartupInfoPresent = $00080000;
  ProcThreadAttributeHandleList = $00020002;
  {$IF CompilerVersion <= 30.0}
  JobObjectExtendedLimitInformationLocal = 9;
  JobObjectLimitKillOnJobCloseLocal = $00002000;
  {$IFEND}

type
  // Local declarations keep compatibility with Delphi Windows header versions.
  TStartupInfoExLocal = record
    StartupInfo: TStartupInfo;
    AttributeList: Pointer;
  end;
  {$IF CompilerVersion <= 30.0}
  TIoCountersLocal = record
    ReadOperationCount, WriteOperationCount, OtherOperationCount: UInt64;
    ReadTransferCount, WriteTransferCount, OtherTransferCount: UInt64;
  end;
  TJobObjectBasicLimitInformationLocal = record
    PerProcessUserTimeLimit, PerJobUserTimeLimit: Int64;
    LimitFlags: DWORD;
    MinimumWorkingSetSize, MaximumWorkingSetSize: NativeUInt;
    ActiveProcessLimit: DWORD;
    Affinity: NativeUInt;
    PriorityClass, SchedulingClass: DWORD;
  end;
  TJobObjectExtendedLimitInformationLocal = record
    BasicLimitInformation: TJobObjectBasicLimitInformationLocal;
    IoInfo: TIoCountersLocal;
    ProcessMemoryLimit, JobMemoryLimit, PeakProcessMemoryUsed,
      PeakJobMemoryUsed: NativeUInt;
  end;
  {$IFEND}

function InitAttributes(List: Pointer; Count, Flags: DWORD;
  var Size: NativeUInt): BOOL; stdcall;
  external kernel32 name 'InitializeProcThreadAttributeList';
function SetAttribute(List: Pointer; Flags: DWORD; Attribute: NativeUInt;
  Value: Pointer; Size: NativeUInt; PreviousValue, ReturnSize: Pointer): BOOL; stdcall;
  external kernel32 name 'UpdateProcThreadAttribute';
procedure FreeAttributes(List: Pointer); stdcall;
  external kernel32 name 'DeleteProcThreadAttributeList';
{$IF CompilerVersion <= 30.0}
function CreateJobObjectLocal(JobAttributes: PSecurityAttributes;
  Name: PChar): THandle; stdcall; external kernel32 name 'CreateJobObjectW';
function SetInformationJobObjectLocal(Job: THandle; InformationClass: Integer;
  Information: Pointer; InformationLength: DWORD): BOOL; stdcall;
  external kernel32 name 'SetInformationJobObject';
function AssignProcessToJobObjectLocal(Job, Process: THandle): BOOL; stdcall;
  external kernel32 name 'AssignProcessToJobObject';
function GetTickCount64Local: UInt64; stdcall; external kernel32 name 'GetTickCount64';
{$ELSE}
function GetTickCount64Local: UInt64;
begin
  Result := Winapi.Windows.GetTickCount64;
end;
{$IFEND}

procedure CloseOwnedHandle(var Handle: THandle);
begin
  if (Handle <> 0) and (Handle <> INVALID_HANDLE_VALUE) then CloseHandle(Handle);
  Handle := 0;
end;

function IsAbsoluteLocalPath(const Value: string): Boolean;
begin
  // Explicit local paths only; no relative cwd, UNC or device namespaces.
  Result := (Length(Value) >= 3) and
    CharInSet(Value[1], ['a'..'z', 'A'..'Z']) and
    (Value[2] = ':') and CharInSet(Value[3], ['\', '/']);
end;

function ValidDirectory(const Value: string): string;
begin
  if not IsAbsoluteLocalPath(Value) or not DirectoryExists(Value) then
    raise EArgumentException.Create('Informe um diretorio local absoluto existente.');
  Result := ExpandFileName(Value);
end;

function ValidExecutable(const Value: string): string;
var
  Ext: string;
begin
  Result := '';
  if not IsAbsoluteLocalPath(Value) or not FileExists(Value) then Exit;
  Ext := LowerCase(ExtractFileExt(Value));
  if (Ext <> '.exe') and (Ext <> '.cmd') then Exit;
  if (Ext = '.cmd') and not IsSafeCmdArgument(Value) then Exit;
  Result := ExpandFileName(Value);
end;

function FindExecutable(const Name: string): string;
var
  Paths: TStringList;
  Directory, Candidate, Root: string;
begin
  Result := '';
  Paths := TStringList.Create;
  try
    // PATH is split explicitly: never search the workspace/current directory.
    Paths.StrictDelimiter := True;
    Paths.Delimiter := ';';
    Paths.QuoteChar := #0;
    Paths.DelimitedText := GetEnvironmentVariable('PATH');
    Root := GetEnvironmentVariable('APPDATA');
    if Root <> '' then Paths.Add(IncludeTrailingPathDelimiter(Root) + 'npm');
    Root := GetEnvironmentVariable('LOCALAPPDATA');
    if Root <> '' then
    begin
      Paths.Add(IncludeTrailingPathDelimiter(Root) + 'npm');
      Paths.Add(IncludeTrailingPathDelimiter(Root) + 'Programs\nodejs');
    end;
    Root := GetEnvironmentVariable('ProgramFiles');
    if Root <> '' then Paths.Add(IncludeTrailingPathDelimiter(Root) + 'nodejs');
    Root := GetEnvironmentVariable('NPM_CONFIG_PREFIX');
    if Root <> '' then Paths.Add(Root);
    for Directory in Paths do
    begin
      Candidate := Trim(Directory);
      if (Length(Candidate) >= 2) and (Candidate[1] = '"') and
        (Candidate[Length(Candidate)] = '"') then
        Candidate := Copy(Candidate, 2, Length(Candidate) - 2);
      if not IsAbsoluteLocalPath(Candidate) then Continue;
      Result := ValidExecutable(IncludeTrailingPathDelimiter(Candidate) + Name);
      if Result <> '' then Exit;
    end;
  finally
    Paths.Free;
  end;
end;

function FindNodeBinary: string;
var
  Candidate, Root: string;
begin
  Result := FindExecutable('node.exe');
  if Result <> '' then Exit;

  // NVM for Windows standard paths
  Root := GetEnvironmentVariable('NVM_SYMLINK');
  if Root <> '' then
  begin
    Candidate := ValidExecutable(IncludeTrailingPathDelimiter(Root) + 'node.exe');
    if Candidate <> '' then Exit(Candidate);
  end;
  Candidate := ValidExecutable('C:\nvm4w\nodejs\node.exe');
  if Candidate <> '' then Exit(Candidate);

  // Standard Program Files and LocalAppData locations
  Root := GetEnvironmentVariable('ProgramFiles');
  if Root <> '' then
  begin
    Candidate := ValidExecutable(IncludeTrailingPathDelimiter(Root) + 'nodejs\node.exe');
    if Candidate <> '' then Exit(Candidate);
  end;
  Root := GetEnvironmentVariable('ProgramW6432');
  if Root <> '' then
  begin
    Candidate := ValidExecutable(IncludeTrailingPathDelimiter(Root) + 'nodejs\node.exe');
    if Candidate <> '' then Exit(Candidate);
  end;
  Root := GetEnvironmentVariable('LOCALAPPDATA');
  if Root <> '' then
  begin
    Candidate := ValidExecutable(IncludeTrailingPathDelimiter(Root) + 'Programs\nodejs\node.exe');
    if Candidate <> '' then Exit(Candidate);
  end;
  Root := GetEnvironmentVariable('APPDATA');
  if Root <> '' then
  begin
    Candidate := ValidExecutable(IncludeTrailingPathDelimiter(Root) + 'npm\node.exe');
    if Candidate <> '' then Exit(Candidate);
  end;

  raise EArgumentException.Create('Node.js (node.exe) nao encontrado no sistema. Verifique a instalacao do Node.js.');
end;

function FindHarness(const CustomPath: string): string;
begin
  if CustomPath <> '' then
  begin
    Result := ValidExecutable(CustomPath);
    if Result = '' then
      raise EArgumentException.Create('Executavel personalizado invalido; use caminho absoluto .exe ou .cmd.');
    Exit;
  end;
  Result := FindExecutable('ewh.cmd');
  if Result = '' then Result := FindExecutable('ewh.exe');
  if Result = '' then Result := FindExecutable('dsh.cmd');
  if Result = '' then Result := FindExecutable('dsh.exe');
  if Result = '' then
    raise EArgumentException.Create('CLI ewh/dsh nao encontrada no PATH/npm. Execute npm install -g @everywhere-harness/ewh ou configure o executavel.');
end;

function SanitizeRuntimeLog(const Value: string): string;
const
  CredentialNames: array[0..7] of string = (
    'EVERYWHERE_API_KEY', 'DEEPSEEK_API_KEY', 'OPENAI_API_KEY',
    'ANTHROPIC_API_KEY', 'GEMINI_API_KEY', 'GOOGLE_API_KEY',
    'AZURE_OPENAI_API_KEY', 'NPM_TOKEN');
var
  Name, Secret, Safe: string;
begin
  Safe := Value;
  // Values are read only for redaction and are never retained in the object.
  for Name in CredentialNames do
  begin
    Secret := GetEnvironmentVariable(Name);
    if Secret <> '' then
      Safe := StringReplace(Safe, Secret, '[omitido]', [rfReplaceAll]);
    Secret := '';
  end;
  Result := RedactLog(Safe);
end;
constructor THarnessRuntime.Create;
begin
  inherited Create;
  FState := hsStopped;
end;

destructor THarnessRuntime.Destroy;
begin
  FOnLog := nil;
  FAvailabilityProbe.Free;
  ReleaseProcess;
  inherited Destroy;
end;

procedure THarnessRuntime.ReleaseProcess;
begin
  // Closing our private job kills only its assigned process tree.
  CloseOwnedHandle(FJob);
  CloseOwnedHandle(FProcess);
  CloseOwnedHandle(FReadPipe);
  FPending := nil;
  FDroppingLine := False;
  FActiveUrl := '';
end;

procedure THarnessRuntime.Stop;
begin
  FStartAfterInstall := False;
  FStartAfterCheck := False;
  FInstallAfterCheck := False;
  FScriptRunning := False;
  FVerifyScript := False;
  FLaunchDirectory := '';
  FLaunchArguments := '';
  FInstalledLauncher := '';
  ReleaseProcess;
  FState := hsStopped;
  FLastError := '';
end;

procedure THarnessRuntime.Log(const Message: string);
var
  Safe: string;
begin
  if FLogCount >= MaxLogLines then Exit;
  Inc(FLogCount);
  if FLogCount = MaxLogLines then Safe := '[limite de logs atingido]'
  else Safe := SanitizeRuntimeLog(Message);
  if Assigned(FOnLog) then
    try
      FOnLog(Safe);
    except
      // A UI log sink must not interrupt process cleanup or polling.
    end;
end;

procedure THarnessRuntime.Fail(const Message: string);
begin
  Stop;
  FState := hsError;
  FLastError := SanitizeRuntimeLog(Message);
  Log(FLastError);
end;

procedure THarnessRuntime.Launch(const Executable, Arguments, Directory: string;
  NewState: THarnessState);
var
  SA: TSecurityAttributes;
  SI: TStartupInfoExLocal;
  PI: TProcessInformation;
  {$IF CompilerVersion <= 30.0}
  Limits: TJobObjectExtendedLimitInformationLocal;
  {$ELSE}
  Limits: TJobObjectExtendedLimitInformation;
  {$IFEND}
  WritePipe, NullInput: THandle;
  Handles: array[0..1] of THandle;
  AttributeSize: NativeUInt;
  AttributesReady, AssignedToJob: Boolean;
  Application, CommandLine: string;
  SystemPath: array[0..MAX_PATH] of Char;
  PathLength: UINT;
begin
  WritePipe := 0;
  NullInput := 0;
  AttributesReady := False;
  AssignedToJob := False;
  FillChar(SI, SizeOf(SI), 0);
  FillChar(PI, SizeOf(PI), 0);
  try
    {$IF CompilerVersion <= 30.0}
    FJob := CreateJobObjectLocal(nil, nil);
    {$ELSE}
    FJob := CreateJobObject(nil, nil);
    {$IFEND}
    if FJob = 0 then RaiseLastOSError;
    FillChar(Limits, SizeOf(Limits), 0);
    {$IF CompilerVersion <= 30.0}
    Limits.BasicLimitInformation.LimitFlags := JobObjectLimitKillOnJobCloseLocal;
    if not SetInformationJobObjectLocal(FJob, JobObjectExtendedLimitInformationLocal,
      @Limits, SizeOf(Limits)) then RaiseLastOSError;
    {$ELSE}
    Limits.BasicLimitInformation.LimitFlags := JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    if not SetInformationJobObject(FJob, JobObjectExtendedLimitInformation,
      @Limits, SizeOf(Limits)) then RaiseLastOSError;
    {$IFEND}
    FillChar(SA, SizeOf(SA), 0);
    SA.nLength := SizeOf(SA);
    SA.bInheritHandle := True;
    if not CreatePipe(FReadPipe, WritePipe, @SA, 0) then RaiseLastOSError;
    if not SetHandleInformation(FReadPipe, HANDLE_FLAG_INHERIT, 0) then RaiseLastOSError;
    NullInput := CreateFile('NUL', GENERIC_READ, FILE_SHARE_READ or FILE_SHARE_WRITE,
      @SA, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, 0);
    if NullInput = INVALID_HANDLE_VALUE then RaiseLastOSError;

    // Restrict inheritance to our pipe/NUL, not unrelated IDE handles.
    AttributeSize := 0;
    InitAttributes(nil, 1, 0, AttributeSize);
    if AttributeSize = 0 then RaiseLastOSError;
    GetMem(SI.AttributeList, AttributeSize);
    if not InitAttributes(SI.AttributeList, 1, 0, AttributeSize) then RaiseLastOSError;
    AttributesReady := True;
    Handles[0] := WritePipe;
    Handles[1] := NullInput;
    if not SetAttribute(SI.AttributeList, 0, ProcThreadAttributeHandleList,
      @Handles[0], SizeOf(Handles), nil, nil) then RaiseLastOSError;
    SI.StartupInfo.cb := SizeOf(SI);
    SI.StartupInfo.dwFlags := STARTF_USESTDHANDLES;
    SI.StartupInfo.hStdInput := NullInput;
    SI.StartupInfo.hStdOutput := WritePipe;
    SI.StartupInfo.hStdError := WritePipe;

    Application := Executable;
    if SameText(ExtractFileExt(Executable), '.cmd') then
    begin
      PathLength := GetSystemDirectory(SystemPath, Length(SystemPath));
      if (PathLength = 0) or (PathLength >= UINT(Length(SystemPath))) then
        raise EArgumentException.Create('Nao foi possivel localizar cmd.exe do Windows.');
      SetString(Application, PChar(@SystemPath[0]), PathLength);
      Application := IncludeTrailingPathDelimiter(Application) + 'cmd.exe';
      // /D disables AutoRun; /V:OFF disables delayed expansion. The outer
      // quote pair is consumed by /S /C. Each inner argument is validated.
      CommandLine := QuoteWindowsArgument(Application) + ' /D /V:OFF /S /C "' +
        QuoteCmdArgument(Executable) + ' ' + Arguments + '"';
    end
    else CommandLine := QuoteWindowsArgument(Application) + ' ' + Arguments;
    UniqueString(CommandLine); // CreateProcessW may modify its command line.
    // nil environment inherits API keys; never read/write a credential file.
    if not CreateProcess(PChar(Application), PChar(CommandLine), nil, nil, True,
      CREATE_SUSPENDED or CREATE_NO_WINDOW or ExtendedStartupInfoPresent,
      nil, PChar(Directory), SI.StartupInfo, PI) then RaiseLastOSError;
    {$IF CompilerVersion <= 30.0}
    if not AssignProcessToJobObjectLocal(FJob, PI.hProcess) then RaiseLastOSError;
    {$ELSE}
    if not AssignProcessToJobObject(FJob, PI.hProcess) then RaiseLastOSError;
    {$IFEND}
    AssignedToJob := True;
    if ResumeThread(PI.hThread) = DWORD(-1) then RaiseLastOSError;
    FProcess := PI.hProcess;
    PI.hProcess := 0;
    FStartedAt := GetTickCount64Local;
    FState := NewState;
  finally
    if PI.hProcess <> 0 then
    begin
      // A failed assignment must never leave the suspended child behind.
      // This handle belongs to the process created above, never a PID lookup.
      if not AssignedToJob then TerminateProcess(PI.hProcess, 1);
      CloseOwnedHandle(PI.hProcess);
    end;
    CloseOwnedHandle(PI.hThread);
    CloseOwnedHandle(WritePipe);
    CloseOwnedHandle(NullInput);
    if AttributesReady then FreeAttributes(SI.AttributeList);
    if SI.AttributeList <> nil then FreeMem(SI.AttributeList);
  end;
end;

function ManagedLauncher: string;
begin
  Result := IncludeTrailingPathDelimiter(ValidDirectory(GetEnvironmentVariable('LOCALAPPDATA'))) +
    'Everywhere\RADStudio\npm-runtime\ewh.cmd';
end;

function ManagedInstallationReady(const Launcher: string): Boolean;
var
  PackageDirectory, Manifest, EntryPath: string;
  Document, Binaries, Entry: TJSONValue;
begin
  Result := False;
  if ValidExecutable(Launcher) = '' then Exit;
  PackageDirectory := ExtractFilePath(Launcher) + 'node_modules\@everywhere-harness\ewh\';
  Manifest := PackageDirectory + 'package.json';
  if not FileExists(Manifest) then Exit;
  Document := nil;
  try
    try
      Document := TJSONObject.ParseJSONValue(TFile.ReadAllText(Manifest));
      if not (Document is TJSONObject) then Exit;
      Binaries := TJSONObject(Document).GetValue('bin');
      if Binaries is TJSONObject then Entry := TJSONObject(Binaries).GetValue('ewh')
      else Entry := Binaries;
      if not (Entry is TJSONString) or (Entry.Value = '') then Exit;
      EntryPath := ExpandFileName(PackageDirectory + StringReplace(Entry.Value, '/', '\', [rfReplaceAll]));
      Result := StartsText(PackageDirectory, EntryPath) and FileExists(EntryPath);
    except
      Result := False;
    end;
  finally
    Document.Free;
  end;
end;

procedure THarnessRuntime.CheckAvailability;
begin
  if FAvailabilityProbe <> nil then Exit;
  FAvailabilityKnown := False;
  FInstalled := False;
  FAvailabilityProbe := THarnessRuntime.Create;
  try
    FAvailabilityProbe.Launch(
      IncludeTrailingPathDelimiter(GetEnvironmentVariable('SystemRoot')) + 'System32\cmd.exe',
      '/d /s /c "dsh --version >nul 2>&1"',
      ValidDirectory(GetEnvironmentVariable('TEMP')), hsStarting);
  except
    FreeAndNil(FAvailabilityProbe);
    FAvailabilityKnown := True;
  end;
end;

procedure THarnessRuntime.PollAvailability;
var
  WaitResult, ExitCode: DWORD;
begin
  if FAvailabilityProbe <> nil then
  begin
    WaitResult := WaitForSingleObject(FAvailabilityProbe.FProcess, 0);
    if (WaitResult = WAIT_TIMEOUT) and
      (GetTickCount64Local - FAvailabilityProbe.FStartedAt < 5000) then Exit;
    FInstalled := (WaitResult = WAIT_OBJECT_0) and
      GetExitCodeProcess(FAvailabilityProbe.FProcess, ExitCode) and (ExitCode = 0);
    FreeAndNil(FAvailabilityProbe);
    FAvailabilityKnown := True;
  end;
  if not FAvailabilityKnown then Exit;
  try
    if FVerifyScript then
    begin
      FVerifyScript := False;
      if FInstalled or ManagedInstallationReady(ManagedLauncher) then
      begin
        FState := hsStopped;
        Log('Instalacao verificada. Inicie o Harness.');
      end
      else Fail('Script concluido, mas o Harness nao foi encontrado.');
    end
    else if FStartAfterCheck then
    begin
      FStartAfterCheck := False;
      StartResolved;
    end
    else if FInstallAfterCheck then
    begin
      FInstallAfterCheck := False;
      if FInstalled then FState := hsStopped
      else BeginOnlineInstall;
    end;
  except
    on E: Exception do Fail(E.Message);
  end;
end;

procedure THarnessRuntime.StartResolved;
begin
  FInstalledLauncher := ManagedLauncher;
  if FInstalled then
    Launch(IncludeTrailingPathDelimiter(GetEnvironmentVariable('SystemRoot')) + 'System32\cmd.exe',
      '/d /s /c "dsh ' + FLaunchArguments + '"', FLaunchDirectory, hsStarting)
  else if ManagedInstallationReady(FInstalledLauncher) then
    Launch(FInstalledLauncher, FLaunchArguments, FLaunchDirectory, hsStarting)
  else if not FAllowInstall then
    Fail('Harness nao encontrado. Use Instalar para escolher npm ou PowerShell.')
  else
  begin
    FStartAfterInstall := True;
    BeginOnlineInstall;
  end;
end;

procedure THarnessRuntime.Start(const Workspace, Executable, Profile: string; Port: Integer; AllowInstall: Boolean);
var
  Directory, Arguments: string;
begin
  if FPolling or (FState in [hsStarting, hsRunning, hsInstalling]) then Exit;
  Stop;
  FLogCount := 0;
  try
    Directory := ValidDirectory(Workspace);
    if not IsSafeProfile(Profile) then
      raise EArgumentException.Create('Perfil invalido: use letras, numeros, hifen ou sublinhado (maximo 64).');
    if (Port < 0) or (Port > 65535) then
      raise EArgumentException.Create('Porta invalida: use 0 (padrao do runtime) ou 1..65535.');
    // Profile contains only the validated ASCII allowlist for either launcher.
    Arguments := '--profile ' + Profile + ' --no-open';
    if Port <> 0 then Arguments := Arguments + ' --port ' + IntToStr(Port);
    FLaunchDirectory := Directory;
    FLaunchArguments := Arguments;
    FAllowInstall := AllowInstall;
    FStartAfterCheck := True;
    FState := hsStarting;
    CheckAvailability;
  except
    on E: Exception do Fail(E.Message);
  end;
end;

procedure THarnessRuntime.BeginOnlineInstall;
var
  Binary, Directory, Prefix: string;
begin
  Directory := ValidDirectory(GetEnvironmentVariable('TEMP'));
  Binary := FindExecutable('npm.cmd');
  if Binary = '' then Binary := FindExecutable('npm.exe');
  if Binary = '' then
    raise EArgumentException.Create('npm nao encontrado. Instale Node.js/npm e reabra a IDE.');
  Prefix := IncludeTrailingPathDelimiter(ValidDirectory(GetEnvironmentVariable('LOCALAPPDATA'))) +
    'Everywhere\RADStudio\npm-runtime';
  if not IsSafeCmdArgument(Prefix) then
    raise EArgumentException.Create('Caminho de instalacao npm contem caracteres inseguros.');
  FInstalledLauncher := IncludeTrailingPathDelimiter(Prefix) + 'ewh.cmd';
  Launch(Binary, 'install --global --prefix ' + QuoteCmdArgument(Prefix) +
    ' --registry=https://registry.npmjs.org --prefer-online --no-audit --no-fund @everywhere-harness/ewh@latest',
    Directory, hsInstalling);
  Log('Instalando ewh@latest online pelo npm; aguarde a conclusao.');
end;

procedure THarnessRuntime.Install(const Script: string);
var
  Home, Item, FileName, Shell: string;
begin
  if FPolling or (FState in [hsStarting, hsRunning, hsInstalling]) then Exit;
  Stop;
  FLogCount := 0;
  try
    if Script <> '' then
    begin
      Home := IncludeTrailingPathDelimiter(GetEnvironmentVariable('USERPROFILE'));
      FileName := ExpandFileName(Script);
      if (Length(Home) < 4) or not StartsText(Home, FileName) or not FileExists(FileName)
        or not SameText(ExtractFileExt(FileName), '.ps1') then
        raise EArgumentException.Create('Selecione um .ps1 na pasta do usuario.');
      Item := FileName;
      while Length(Item) > Length(Home) do
      begin
        if (GetFileAttributes(PChar(Item)) and FILE_ATTRIBUTE_REPARSE_POINT) <> 0 then
          raise EArgumentException.Create('Links nao sao permitidos no caminho do script.');
        Item := ExtractFileDir(Item);
      end;
      Shell := IncludeTrailingPathDelimiter(GetEnvironmentVariable('SystemRoot')) +
        'System32\WindowsPowerShell\v1.0\powershell.exe';
      Launch(Shell, '-NoProfile -NonInteractive -File ' + QuoteWindowsArgument(FileName),
        ExtractFileDir(FileName), hsInstalling);
      FScriptRunning := True;
      Exit;
    end;
    FInstallAfterCheck := True;
    FState := hsInstalling;
    CheckAvailability;
  except
    on E: Exception do Fail(E.Message);
  end;
end;

procedure THarnessRuntime.StartDebug(const ProjectPath, Profile: string; Port: Integer);
var
  Directory, NodeBinary, SourceBin, EffectiveProfile, Arguments: string;
begin
  if FPolling or (FState in [hsStarting, hsRunning, hsInstalling]) then Exit;
  Stop;
  FLogCount := 0;
  try
    Directory := ValidDirectory(ProjectPath);
    SourceBin := IncludeTrailingPathDelimiter(Directory) + 'apps\cli\src\bin.ts';
    if not FileExists(SourceBin) then
      raise EArgumentException.Create('O diretorio selecionado nao e um checkout do TOTVS V&D CODE (apps\cli\src\bin.ts nao encontrado).');
    EffectiveProfile := Trim(Profile);
    if EffectiveProfile = '' then EffectiveProfile := 'web';
    if not IsSafeProfile(EffectiveProfile) then
      raise EArgumentException.Create('Perfil invalido: use letras, numeros, hifen ou sublinhado (maximo 64).');
    if (Port < 0) or (Port > 65535) then
      raise EArgumentException.Create('Porta invalida: use 0 (padrao do runtime) ou 1..65535.');
    NodeBinary := FindNodeBinary;
    Arguments := '--import tsx/esm ' + QuoteWindowsArgument(SourceBin) + ' --profile ' + EffectiveProfile + ' --no-open';
    if Port <> 0 then Arguments := Arguments + ' --port ' + IntToStr(Port);
    Launch(NodeBinary, Arguments, Directory, hsStarting);
    Log('Iniciando TOTVS V&D CODE em modo debug no projeto selecionado.');
  except
    on E: Exception do Fail(E.Message);
  end;
end;

procedure THarnessRuntime.FinishLine;
var
  Line, Url: string;
begin
  if FDroppingLine then
  begin
    FPending := nil;
    FDroppingLine := False;
    Log('[linha longa omitida]');
    Exit;
  end;
  Line := TEncoding.UTF8.GetString(FPending);
  FPending := nil;
  if (Length(Line) > 0) and (Line[Length(Line)] = #13) then
    Delete(Line, Length(Line), 1);
  if (FState = hsStarting) and TryExtractHarnessUrl(Line, Url) then
  begin
    FActiveUrl := Url;
    FState := hsRunning;
    Log('Harness pronto; URL autenticada nao sera exibida nos logs.');
  end
  else if Line <> '' then Log(Line);
end;

procedure THarnessRuntime.Consume(const Buffer; Count: Cardinal);
var
  Bytes: PByte;
  I, Size: Integer;
begin
  Bytes := @Buffer;
  for I := 0 to Integer(Count) - 1 do
  begin
    if Bytes[I] = 10 then FinishLine
    else if not FDroppingLine then
    begin
      Size := Length(FPending);
      if Size >= MaxLineBytes then
      begin
        FPending := nil;
        FDroppingLine := True;
      end
      else
      begin
        SetLength(FPending, Size + 1);
        FPending[Size] := Bytes[I];
      end;
    end;
    if FProcess = 0 then Exit; // OnLog may have called Stop.
  end;
end;

procedure THarnessRuntime.Poll;
var
  Buffer: array[0..4095] of Byte;
  Available, ReadCount, ToRead, Budget, ExitCode, ErrorCode: DWORD;
  WasInstalling: Boolean;
  WaitResult: DWORD;
begin
  if not FPolling then PollAvailability;
  if FPolling or (FProcess = 0) then Exit;
  FPolling := True;
  try
    // Check the install deadline before draining: continuous output must not postpone it.
    if (FState = hsInstalling) and (GetTickCount64Local - FStartedAt >= InstallTimeoutMs) then
    begin
      Fail('Tempo limite de instalacao excedido (15 minutos).');
      Exit;
    end;
    Budget := PollByteBudget;
    while (FReadPipe <> 0) and (Budget > 0) do
    begin
      if not PeekNamedPipe(FReadPipe, nil, 0, nil, @Available, nil) then
      begin
        ErrorCode := GetLastError;
        if ErrorCode = ERROR_BROKEN_PIPE then Break;
        Fail('Falha ao consultar saida do processo (Win32 ' + IntToStr(ErrorCode) + ').');
        Exit;
      end;
      if Available = 0 then Break;
      ToRead := Available;
      if ToRead > SizeOf(Buffer) then ToRead := SizeOf(Buffer);
      if ToRead > Budget then ToRead := Budget;
      // Single UI reader: read only the bytes PeekNamedPipe already found.
      if not ReadFile(FReadPipe, Buffer, ToRead, ReadCount, nil) then
      begin
        Fail('Falha ao ler saida do processo.');
        Exit;
      end;
      if ReadCount = 0 then Break;
      Dec(Budget, ReadCount);
      Consume(Buffer, ReadCount);
      if FProcess = 0 then Exit;
    end;
    WaitResult := WaitForSingleObject(FProcess, 0);
    if WaitResult = WAIT_FAILED then
    begin
      Fail('Falha ao consultar o estado do processo.');
      Exit;
    end;
    if WaitResult = WAIT_OBJECT_0 then
    begin
      // Drain remaining bounded output in later ticks, without blocking UI.
      if Budget = 0 then Exit;
      if (Length(FPending) > 0) or FDroppingLine then FinishLine;
      if FProcess = 0 then Exit;
      if not GetExitCodeProcess(FProcess, ExitCode) then
      begin
        Fail('Nao foi possivel consultar o resultado do processo.');
        Exit;
      end;
      WasInstalling := FState = hsInstalling;
      if WasInstalling and (ExitCode = 0) then
      begin
        if FScriptRunning then
        begin
          ReleaseProcess;
          FScriptRunning := False;
          FVerifyScript := True;
          CheckAvailability;
        end
        else if FStartAfterInstall then
        begin
          FStartAfterInstall := False;
          ReleaseProcess;
          try
            if not ManagedInstallationReady(FInstalledLauncher) then
              raise EArgumentException.Create('npm concluiu sem uma instalacao ewh completa (launcher, manifesto e entrada).');
            Launch(FInstalledLauncher, FLaunchArguments, FLaunchDirectory, hsStarting);
            Log('Instalacao concluida. Iniciando ewh no workspace selecionado.');
          except
            on E: Exception do Fail(E.Message);
          end;
        end
        else
        begin
          Stop;
          Log('Instalacao concluida. Inicie o Harness explicitamente.');
        end;
      end
      else Fail('Processo encerrado (codigo ' + IntToStr(ExitCode) + ').');
      Exit;
    end;

  finally
    FPolling := False;
  end;
end;

end.
