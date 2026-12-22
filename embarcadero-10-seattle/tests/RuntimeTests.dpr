program RuntimeTests;

{$APPTYPE CONSOLE}
{$ASSERTIONS ON}

uses
  Winapi.Windows, System.SysUtils, System.IOUtils,
  Everywhere.Runtime in '..\src\Everywhere.Runtime.pas';

procedure Run;
var
  Root, Prefix, Capture, OriginalPath, OriginalLocal, Launcher, PackageDirectory: string;
  Runtime: THarnessRuntime;
  Started: Cardinal;
  UnusedHandle: THandle;
begin
  Root := TPath.Combine(TPath.GetTempPath, 'Everywhere-Runtime-Test-' + IntToStr(GetCurrentProcessId));
  Prefix := TPath.Combine(Root, 'Everywhere\RADStudio\npm-runtime');
  ForceDirectories(Prefix);
  Capture := TPath.Combine(Root, 'arguments.txt');
  Launcher := TPath.Combine(Prefix, 'ewh.cmd');
  PackageDirectory := TPath.Combine(Prefix, 'node_modules\@everywhere-harness\ewh');
  ForceDirectories(TPath.Combine(PackageDirectory, 'bin'));
  TFile.WriteAllText(TPath.Combine(Root, 'manifest.json'),
    '{"name":"@everywhere-harness/ewh","bin":{"ewh":"bin/ewh.js"}}', TEncoding.ASCII);
  TFile.WriteAllText(TPath.Combine(PackageDirectory, 'bin\ewh.js'), '', TEncoding.ASCII);
  if TFile.Exists(TPath.Combine(PackageDirectory, 'package.json')) then
    TFile.Delete(TPath.Combine(PackageDirectory, 'package.json'));
  OriginalPath := GetEnvironmentVariable('PATH');
  OriginalLocal := GetEnvironmentVariable('LOCALAPPDATA');
  Runtime := THarnessRuntime.Create;
  try
    SetEnvironmentVariable('PATH', PChar(Root));
    SetEnvironmentVariable('LOCALAPPDATA', PChar(Root));
    TFile.WriteAllText(TPath.Combine(Root, 'npm.cmd'),
      '@echo off' + #13#10 + 'echo %* > "' + Capture + '"' + #13#10 +
      'copy /y "' + TPath.Combine(Root, 'manifest.json') + '" "' +
      TPath.Combine(PackageDirectory, 'package.json') + '" >nul' + #13#10 + 'exit /b 0', TEncoding.ASCII);
    TFile.WriteAllText(Launcher,
      '@echo off' + #13#10 + '"' + ParamStr(0) + '" --child %*', TEncoding.ASCII);
    Runtime.Start(Root, '', 'web', 4321, False);
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.State <> hsStarting then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 10000;
    Assert(Runtime.State = hsError, 'Auto start must report a missing Harness');
    Assert(not FileExists(Capture), 'Auto start must not invoke npm');
    Writeln('PASS: auto start does not install a missing runtime');
    Runtime.Install(TPath.Combine(Root, 'npm.cmd'));
    Assert(Runtime.State = hsError, 'Only .ps1 installers are accepted');
    Assert(not FileExists(Capture));
    Writeln('PASS: non-PowerShell installer rejected');
    Runtime.Start(Root, 'C:\ignored-custom.exe', 'web', 4321);
    Assert(Runtime.State = hsStarting, 'Play must check dsh before installing');
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.State in [hsRunning, hsError] then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 30000;
    Assert(Runtime.State = hsRunning, 'Install must launch managed ewh; state=' +
      IntToStr(Ord(Runtime.State)) + ': ' + Runtime.LastError);
    Assert(Runtime.ActiveUrl = 'http://127.0.0.1:4321/', 'Readiness must be consumed');
    Assert(Pos('--prefer-online', TFile.ReadAllText(Capture)) > 0);
    Assert(Pos('--registry=https://registry.npmjs.org', TFile.ReadAllText(Capture)) > 0);
    Assert(Pos('@everywhere-harness/ewh@latest', TFile.ReadAllText(Capture)) > 0);
    Runtime.Stop;
    Assert(Runtime.State = hsStopped);
    Writeln('PASS: npm online arguments, install then managed ewh, profile/port, stop');

    TFile.WriteAllText(TPath.Combine(Root, 'npm.cmd'), '@exit /b 7', TEncoding.ASCII);
    Runtime.Start(Root, '', 'web', 4321);
    Assert(Runtime.State = hsStarting, 'Second Play must skip npm');
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.State in [hsRunning, hsError] then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 30000;
    Assert(Runtime.State = hsRunning, 'Installed CLI must start without npm');
    Runtime.Stop;
    Writeln('PASS: second Play reuses installation without npm');

    TFile.Delete(TPath.Combine(PackageDirectory, 'bin\ewh.js'));
    Runtime.Start(Root, '', 'web', 0);
    Assert(Runtime.State = hsStarting, 'Missing entrypoint must check dsh before repair');
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.State = hsError then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 30000;
    Assert(Runtime.State = hsError, 'Failed npm must not launch existing ewh');
    Assert(Runtime.ActiveUrl = '');
    Writeln('PASS: failed install does not fall back to local CLI');

    Runtime.Start(Root, '', 'web', 0);
    Runtime.Stop;
    Runtime.Poll;
    Assert(Runtime.State = hsStopped);
    Assert(Runtime.ActiveUrl = '');
    Writeln('PASS: cancellation prevents deferred launch');

    TFile.WriteAllText(TPath.Combine(Root, 'dsh.cmd'),
      '@echo off' + #13#10 + 'if "%1"=="--version" exit /b 0' + #13#10 +
      '"' + ParamStr(0) + '" --child %*', TEncoding.ASCII);
    TFile.Delete(Capture);
    Runtime.Install;
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.AvailabilityKnown then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 10000;
    Assert(Runtime.IsInstalled, 'dsh --version must detect the external application');
    Assert(Runtime.State = hsStopped, 'Existing dsh must block installation');
    Assert(not TFile.Exists(Capture), 'Existing dsh must not invoke npm');
    Runtime.Start(Root, '', 'web', 4321);
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.State in [hsRunning, hsError] then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 10000;
    Assert(Runtime.State = hsRunning, 'Detected dsh must start without npm');
    Runtime.Stop;
    Writeln('PASS: external dsh blocks installation and starts without npm');

    TFile.WriteAllText(TPath.Combine(Root, 'dsh.cmd'), '@exit /b 7', TEncoding.ASCII);
    Runtime.CheckAvailability;
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.AvailabilityKnown then Break;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 10, QS_ALLINPUT);
    until GetTickCount - Started > 10000;
    Assert(Runtime.AvailabilityKnown and not Runtime.IsInstalled,
      'A failing dsh --version must not count as installed');
    Writeln('PASS: failing dsh --version is not accepted as an installation');
  finally
    Runtime.Free;
    SetEnvironmentVariable('PATH', PChar(OriginalPath));
    SetEnvironmentVariable('LOCALAPPDATA', PChar(OriginalLocal));
  end;
end;

begin
  try
    if ParamStr(1) = '--child' then
    begin
      Assert(ParamStr(2) = '--profile');
      Assert(ParamStr(3) = 'web');
      Assert(ParamStr(4) = '--no-open');
      Assert(ParamStr(5) = '--port');
      Assert(ParamStr(6) = '4321');
      Writeln('ewh web: http://127.0.0.1:4321/');
      Flush(Output);
      WaitForSingleObject(GetCurrentProcess, INFINITE);
    end
    else Run;
  except
    on Error: Exception do
    begin
      Writeln(Error.ClassName + ': ' + Error.Message);
      ExitCode := 1;
    end;
  end;
end.