program WebView2SmokeTests;

{$APPTYPE CONSOLE}
{$ASSERTIONS ON}

uses
  Winapi.Windows, Winapi.ActiveX, System.Win.ComObj, System.SysUtils, System.Classes, System.Types,
  System.IOUtils, Vcl.Forms, Vcl.Controls,
  Everywhere.WebView2.Seattle in '..\src\Everywhere.WebView2.Seattle.pas',
  Everywhere.Runtime in '..\src\Everywhere.Runtime.pas';

type
  TTestHost = class(TSeattleWebView2Host)
  public
    procedure RecreateHost;
  end;

procedure TTestHost.RecreateHost;
begin
  RecreateWnd;
end;

procedure WaitForPage(Host: TTestHost; GreenPage: Boolean);
var
  Started: Cardinal;
  Device: HDC;
  Pixel: COLORREF;
  Position: TPoint;
  UnusedHandle: THandle;
  SampleIndex: Integer;
  FirstPixel: COLORREF;
  DifferentPixels: Boolean;
begin
  Started := GetTickCount;
  repeat
    Application.ProcessMessages;
    if Host.State = swsFailed then
      raise Exception.CreateFmt('WebView2 HRESULT=%x', [Cardinal(Host.LastError)]);
    if Host.HasNavigated then
    begin
      Position := Host.ClientToScreen(Point(100, 100));
      Device := GetDC(0);
      try
        Pixel := GetPixel(Device, Position.X, Position.Y);
        FirstPixel := Pixel;
        DifferentPixels := False;
        for SampleIndex := 1 to 40 do
          if GetPixel(Device, Position.X + SampleIndex * 10,
            Position.Y + (SampleIndex mod 12) * 10) <> FirstPixel then
            DifferentPixels := True;
      finally
        ReleaseDC(0, Device);
      end;
      if GreenPage and (Pixel = RGB(17, 204, 85)) then Exit;
      if not GreenPage and DifferentPixels then Exit;
    end;
    UnusedHandle := 0;
    MsgWaitForMultipleObjects(0, UnusedHandle, False, 20, QS_ALLINPUT);
  until GetTickCount - Started >= 20000;
  raise Exception.Create('Timeout: expected completed navigation and rendered pixels');
end;

procedure Run;
var
  Form: TForm;
  Host: TTestHost;
  DirectoryName, PagePath, URL, Expected: string;
  Runtime: THarnessRuntime;
  Started: Cardinal;
  UnusedHandle: THandle;
  GreenPage: Boolean;
begin
  DirectoryName := TPath.Combine(TPath.GetTempPath, 'Everywhere-WebView2-Smoke-' +
    IntToStr(GetCurrentProcessId));
  ForceDirectories(DirectoryName);
  PagePath := TPath.Combine(DirectoryName, 'render.html');
  TFile.WriteAllText(PagePath,
    '<!doctype html><html><body style="margin:0;background:rgb(17,204,85)">WebView2 Seattle</body></html>');
  URL := 'file:///' + StringReplace(PagePath, '\', '/', [rfReplaceAll]);
  GreenPage := ParamCount = 0;
  Runtime := THarnessRuntime.Create;
  Runtime.OnLog :=
    procedure(Text: string)
    begin
      Writeln(Text);
    end;
  try
  if not GreenPage then
  begin
    Runtime.StartDebug(ParamStr(1), 'web', 3082);
    Started := GetTickCount;
    repeat
      Runtime.Poll;
      if Runtime.State = hsError then raise Exception.Create(Runtime.LastError);
      if Runtime.ActiveUrl <> '' then Break;
      Application.ProcessMessages;
      UnusedHandle := 0;
      MsgWaitForMultipleObjects(0, UnusedHandle, False, 20, QS_ALLINPUT);
    until GetTickCount - Started >= 60000;
    if Runtime.ActiveUrl = '' then raise Exception.Create('Runtime startup timeout');
    URL := Runtime.ActiveUrl;
  end;
  Expected := Copy(URL, 1, Length(URL));
  UniqueString(Expected);
  Form := TForm.CreateNew(nil);
  try
    Form.SetBounds(60, 60, 640, 480);
    Form.FormStyle := fsStayOnTop;
    Host := TTestHost.Create(Form);
    Host.Parent := Form;
    Host.Align := alClient;
    Form.Show;
    Host.CreateWebView(TPath.Combine(ExtractFilePath(ParamStr(0)), 'WebView2Loader.dll'),
      TPath.Combine(DirectoryName, 'profile'));
    Assert(Host.Navigate(URL), 'Navigation rejected');
    WaitForPage(Host, GreenPage);
    Assert(URL = Expected, 'Navigate corrupted the input URL');
    if not GreenPage then Assert(Runtime.ActiveUrl = Expected, 'Runtime URL corrupted');
    Writeln('PASS: navigation, unchanged URL and rendered pixels');
    Form.Hide;
    Application.ProcessMessages;
    Form.Show;
    WaitForPage(Host, GreenPage);
    Writeln('PASS: hide/show');
    Host.RecreateHost;
    WaitForPage(Host, GreenPage);
    Writeln('PASS: HWND recreation');
    Host.CloseWebView;
    Host.CloseWebView;
    Writeln('PASS: repeated controller close');
  finally
    Form.Free;
  end;
  Writeln('PASS: VCL destruction');
  finally
    Runtime.Free;
  end;
end;

begin
  try
    OleCheck(CoInitializeEx(nil, COINIT_APARTMENTTHREADED));
    try
      Application.Initialize;
      Run;
    finally
      CoUninitialize;
    end;
  except
    on Error: Exception do
    begin
      Writeln(Error.ClassName + ': ' + Error.Message);
      Halt(1);
    end;
  end;
end.