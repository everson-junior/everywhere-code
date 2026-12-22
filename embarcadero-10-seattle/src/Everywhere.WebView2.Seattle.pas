unit Everywhere.WebView2.Seattle;

interface

uses
  Winapi.Windows, Winapi.Messages, System.SysUtils, System.Classes, Vcl.Controls;

type
  TSeattleWebView2State = (swsIdle, swsCreating, swsReady, swsFailed);
  TSeattleWebView2ErrorEvent = procedure(Sender: TObject; Code: HRESULT) of object;

  TSeattleWebView2Host = class(TCustomControl)
  private
    FState: TSeattleWebView2State;
    FLastError: HRESULT;
    FPendingUrl: string;
    FLoaderPath: string;
    FUserDataFolder: string;
    FController: IUnknown;
    FWebView: IUnknown;
    FEnvironmentHandler: IUnknown;
    FControllerHandler: IUnknown;
    FNavigationHandler: IUnknown;
    FNavigationToken: Int64;
    FNavigationRegistered: Boolean;
    FNavigationSucceeded: Boolean;
    FOnReady: TNotifyEvent;
    FOnError: TSeattleWebView2ErrorEvent;
    procedure EnvironmentCompleted(Code: HRESULT; const Environment: IUnknown);
    procedure ControllerCompleted(Code: HRESULT; const Controller: IUnknown);
    procedure Fail(Code: HRESULT);
    procedure UpdateBounds;
    procedure CMShowingChanged(var Message: TMessage); message CM_SHOWINGCHANGED;
  protected
    procedure CreateWnd; override;
    procedure DestroyWnd; override;
    procedure Resize; override;
  public
    destructor Destroy; override;
    procedure CreateWebView(const LoaderPath, UserDataFolder: string);
    procedure CloseWebView;
    function Navigate(const URL: string): Boolean;
    function HasNavigated: Boolean;
    property State: TSeattleWebView2State read FState;
    property LastError: HRESULT read FLastError;
    property OnReady: TNotifyEvent read FOnReady write FOnReady;
    property OnError: TSeattleWebView2ErrorEvent read FOnError write FOnError;
  end;

function SeattleWebView2ModuleDirectory: string;

implementation

type
  ICoreWebView2 = interface;
  ICoreWebView2Controller = interface;
  ICoreWebView2Environment = interface;
  ICoreWebView2NavigationCompletedEventArgs = interface;
  ICoreWebView2NavigationCompletedEventHandler = interface;

  ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler = interface(IUnknown)
    ['{4E8A3389-C9D8-4BD2-B6B5-124FEE6CC14D}']
    function Invoke(ErrorCode: HRESULT;
      const CreatedEnvironment: ICoreWebView2Environment): HRESULT; stdcall;
  end;

  ICoreWebView2CreateCoreWebView2ControllerCompletedHandler = interface(IUnknown)
    ['{6C4819F3-C9B7-4260-8127-C9F5BDE7F68C}']
    function Invoke(ErrorCode: HRESULT;
      const CreatedController: ICoreWebView2Controller): HRESULT; stdcall;
  end;

  ICoreWebView2Environment = interface(IUnknown)
    ['{B96D755E-0319-4E92-A296-23436F46A1FC}']
    function CreateCoreWebView2Controller(ParentWindow: HWND;
      const Handler: ICoreWebView2CreateCoreWebView2ControllerCompletedHandler): HRESULT; stdcall;
  end;

  ICoreWebView2Controller = interface(IUnknown)
    ['{4D00C0D1-9434-4EB6-8078-8697A560334F}']
    function GetIsVisible(out IsVisible: BOOL): HRESULT; stdcall;
    function SetIsVisible(IsVisible: BOOL): HRESULT; stdcall;
    function GetBounds(out Bounds: TRect): HRESULT; stdcall;
    function SetBounds(Bounds: TRect): HRESULT; stdcall;
    function GetZoomFactor(out ZoomFactor: Double): HRESULT; stdcall;
    function SetZoomFactor(ZoomFactor: Double): HRESULT; stdcall;
    function AddZoomFactorChanged(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveZoomFactorChanged(Token: Int64): HRESULT; stdcall;
    function SetBoundsAndZoomFactor(Bounds: TRect; ZoomFactor: Double): HRESULT; stdcall;
    function MoveFocus(Reason: Integer): HRESULT; stdcall;
    function AddMoveFocusRequested(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveMoveFocusRequested(Token: Int64): HRESULT; stdcall;
    function AddGotFocus(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveGotFocus(Token: Int64): HRESULT; stdcall;
    function AddLostFocus(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveLostFocus(Token: Int64): HRESULT; stdcall;
    function AddAcceleratorKeyPressed(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveAcceleratorKeyPressed(Token: Int64): HRESULT; stdcall;
    function GetParentWindow(out ParentWindow: HWND): HRESULT; stdcall;
    function SetParentWindow(ParentWindow: HWND): HRESULT; stdcall;
    function NotifyParentWindowPositionChanged: HRESULT; stdcall;
    function Close: HRESULT; stdcall;
    function GetCoreWebView2(out CoreWebView2: ICoreWebView2): HRESULT; stdcall;
  end;

  ICoreWebView2 = interface(IUnknown)
    ['{76ECEACB-0462-4D94-AC83-423A6793775E}']
    function GetSettings(out Settings: IUnknown): HRESULT; stdcall;
    function GetSource(out URI: PWideChar): HRESULT; stdcall;
    function Navigate(URI: PWideChar): HRESULT; stdcall;
    function NavigateToString(HTMLContent: PWideChar): HRESULT; stdcall;
    function AddNavigationStarting(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveNavigationStarting(Token: Int64): HRESULT; stdcall;
    function AddContentLoading(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveContentLoading(Token: Int64): HRESULT; stdcall;
    function AddSourceChanged(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveSourceChanged(Token: Int64): HRESULT; stdcall;
    function AddHistoryChanged(const Handler: IUnknown; out Token: Int64): HRESULT; stdcall;
    function RemoveHistoryChanged(Token: Int64): HRESULT; stdcall;
    function AddNavigationCompleted(
      const Handler: ICoreWebView2NavigationCompletedEventHandler;
      out Token: Int64): HRESULT; stdcall;
    function RemoveNavigationCompleted(Token: Int64): HRESULT; stdcall;
  end;

  ICoreWebView2NavigationCompletedEventArgs = interface(IUnknown)
    ['{30D68B7D-20D9-4752-A9CA-EC8448FBB5C1}']
    function GetIsSuccess(out IsSuccess: BOOL): HRESULT; stdcall;
    function GetWebErrorStatus(out WebErrorStatus: Integer): HRESULT; stdcall;
    function GetNavigationId(out NavigationId: UInt64): HRESULT; stdcall;
  end;

  ICoreWebView2NavigationCompletedEventHandler = interface(IUnknown)
    ['{D33A35BF-1C49-4F98-93AB-006E0533FE1C}']
    function Invoke(const Sender: ICoreWebView2;
      const Args: ICoreWebView2NavigationCompletedEventArgs): HRESULT; stdcall;
  end;

  TEnvironmentHandler = class(TInterfacedObject,
    ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler)
  private
    FOwner: TSeattleWebView2Host;
  public
    constructor Create(AOwner: TSeattleWebView2Host);
    procedure Detach;
    function Invoke(ErrorCode: HRESULT;
      const CreatedEnvironment: ICoreWebView2Environment): HRESULT; stdcall;
  end;

  TControllerHandler = class(TInterfacedObject,
    ICoreWebView2CreateCoreWebView2ControllerCompletedHandler)
  private
    FOwner: TSeattleWebView2Host;
  public
    constructor Create(AOwner: TSeattleWebView2Host);
    procedure Detach;
    function Invoke(ErrorCode: HRESULT;
      const CreatedController: ICoreWebView2Controller): HRESULT; stdcall;
  end;

  TCreateEnvironment = function(BrowserExecutableFolder, UserDataFolder: PWideChar;
    EnvironmentOptions: IUnknown;
    const Handler: ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler): HRESULT; stdcall;

  TNavigationHandler = class(TInterfacedObject, ICoreWebView2NavigationCompletedEventHandler)
  private
    FOwner: TSeattleWebView2Host;
  public
    constructor Create(Owner: TSeattleWebView2Host);
    procedure Detach;
    function Invoke(const Sender: ICoreWebView2;
      const Args: ICoreWebView2NavigationCompletedEventArgs): HRESULT; stdcall;
  end;

var
  LoaderModule: HMODULE;
  CreateEnvironmentAddress: Pointer;

function GetModuleHandleEx(dwFlags: DWORD; lpModuleName: PChar;
  var phModule: HMODULE): BOOL; stdcall; external kernel32 name 'GetModuleHandleExW';
procedure CoTaskMemFree(PV: Pointer); stdcall; external 'ole32.dll';

procedure TraceWebView2(const Text: string);
var
  Trace: TextFile;
  DirectoryName: string;
begin
  DirectoryName := GetEnvironmentVariable('LOCALAPPDATA') + '\Everywhere\RADStudio';
  ForceDirectories(DirectoryName);
  AssignFile(Trace, IncludeTrailingPathDelimiter(DirectoryName) + 'webview2-seattle.log');
  try
    if FileExists(IncludeTrailingPathDelimiter(DirectoryName) + 'webview2-seattle.log') then
      Append(Trace)
    else
      Rewrite(Trace);
    Writeln(Trace, FormatDateTime('yyyy-mm-dd hh:nn:ss.zzz', Now) + ' ' + Text);
  finally
    CloseFile(Trace);
  end;
end;

function SeattleWebView2ModuleDirectory: string;
const
  GetModuleHandleExFlagFromAddress = $00000004;
  GetModuleHandleExFlagUnchangedRefCount = $00000002;
var
  Module: HMODULE;
  Path: array[0..MAX_PATH - 1] of Char;
begin
  Module := 0;
  if not GetModuleHandleEx(GetModuleHandleExFlagFromAddress or
    GetModuleHandleExFlagUnchangedRefCount, PChar(@SeattleWebView2ModuleDirectory), Module) then
    RaiseLastOSError;
  if GetModuleFileName(Module, Path, Length(Path)) = 0 then RaiseLastOSError;
  Result := ExtractFilePath(Path);
end;

function HResultFromWin32(Code: DWORD): HRESULT;
begin
  if Code <= 0 then Result := HRESULT(Code)
  else Result := HRESULT((Code and $0000FFFF) or (7 shl 16) or $80000000);
end;

constructor TEnvironmentHandler.Create(AOwner: TSeattleWebView2Host);
begin
  inherited Create;
  FOwner := AOwner;
end;

function TEnvironmentHandler.Invoke(ErrorCode: HRESULT;
  const CreatedEnvironment: ICoreWebView2Environment): HRESULT;
begin
  Result := S_OK;
  if FOwner <> nil then FOwner.EnvironmentCompleted(ErrorCode, CreatedEnvironment);
end;

procedure TEnvironmentHandler.Detach;
begin
  FOwner := nil;
end;

constructor TControllerHandler.Create(AOwner: TSeattleWebView2Host);
begin
  inherited Create;
  FOwner := AOwner;
end;

function TControllerHandler.Invoke(ErrorCode: HRESULT;
  const CreatedController: ICoreWebView2Controller): HRESULT;
begin
  Result := S_OK;
  if FOwner <> nil then FOwner.ControllerCompleted(ErrorCode, CreatedController);
end;

procedure TControllerHandler.Detach;
begin
  FOwner := nil;
end;

destructor TSeattleWebView2Host.Destroy;
begin
  FLoaderPath := '';
  CloseWebView;
  inherited;
end;

constructor TNavigationHandler.Create(Owner: TSeattleWebView2Host);
begin
  inherited Create;
  FOwner := Owner;
end;

procedure TNavigationHandler.Detach;
begin
  FOwner := nil;
end;

function TNavigationHandler.Invoke(const Sender: ICoreWebView2;
  const Args: ICoreWebView2NavigationCompletedEventArgs): HRESULT;
var
  Success: BOOL;
  Status: Integer;
begin
  Result := S_OK;
  if (FOwner = nil) or (Args = nil) then Exit;
  Success := False;
  Status := 0;
  if Args.GetIsSuccess(Success) < 0 then Exit;
  Args.GetWebErrorStatus(Status);
  FOwner.FNavigationSucceeded := Success;
  TraceWebView2(Format('navigation completed success=%s status=%d',
    [BoolToStr(Success, True), Status]));
end;

procedure TSeattleWebView2Host.CreateWnd;
begin
  inherited;
  if (FLoaderPath <> '') and (FState = swsIdle) then
  begin
    TraceWebView2('host HWND recreated; creating controller');
    CreateWebView(FLoaderPath, FUserDataFolder);
  end;
end;

procedure TSeattleWebView2Host.DestroyWnd;
begin
  if FState <> swsIdle then
  begin
    TraceWebView2('host HWND destroyed; closing controller');
    CloseWebView;
  end;
  inherited;
end;

procedure TSeattleWebView2Host.Fail(Code: HRESULT);
begin
  TraceWebView2('failed HRESULT=0x' + IntToHex(Cardinal(Code), 8));
  FLastError := Code;
  FState := swsFailed;
  if Assigned(FOnError) then FOnError(Self, Code);
end;

procedure TSeattleWebView2Host.CreateWebView(const LoaderPath, UserDataFolder: string);
var
  Code: HRESULT;
begin
  TraceWebView2('create requested loader=' + LoaderPath);
  if FState = swsCreating then Exit;
  CloseWebView;
  FLoaderPath := LoaderPath;
  FState := swsCreating;
  FUserDataFolder := UserDataFolder;
  ForceDirectories(FUserDataFolder);
  if LoaderModule = 0 then LoaderModule := LoadLibrary(PChar(LoaderPath));
  if LoaderModule = 0 then
  begin
    Fail(HResultFromWin32(GetLastError));
    Exit;
  end;
  if CreateEnvironmentAddress = nil then
    CreateEnvironmentAddress := Winapi.Windows.GetProcAddress(LoaderModule,
      PAnsiChar(AnsiString('CreateCoreWebView2EnvironmentWithOptions')));
  if CreateEnvironmentAddress = nil then
  begin
    Fail(E_NOINTERFACE);
    Exit;
  end;
  HandleNeeded;
  FEnvironmentHandler := TEnvironmentHandler.Create(Self);
  Code := TCreateEnvironment(CreateEnvironmentAddress)(nil, PWideChar(FUserDataFolder), nil,
    FEnvironmentHandler as ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler);
  TraceWebView2('create environment returned HRESULT=0x' + IntToHex(Cardinal(Code), 8));
  if Code < 0 then Fail(Code);
end;

procedure TSeattleWebView2Host.EnvironmentCompleted(Code: HRESULT;
  const Environment: IUnknown);
var
  WebEnvironment: ICoreWebView2Environment;
begin
  TraceWebView2('environment callback HRESULT=0x' + IntToHex(Cardinal(Code), 8));
  FEnvironmentHandler := nil;
  if (Code < 0) or not Supports(Environment, ICoreWebView2Environment, WebEnvironment) then
  begin
    if Code >= 0 then Code := E_NOINTERFACE;
    Fail(Code);
    Exit;
  end;
  FControllerHandler := TControllerHandler.Create(Self);
  Code := WebEnvironment.CreateCoreWebView2Controller(Handle,
    FControllerHandler as ICoreWebView2CreateCoreWebView2ControllerCompletedHandler);
  TraceWebView2('create controller returned HRESULT=0x' + IntToHex(Cardinal(Code), 8));
  if Code < 0 then Fail(Code);
end;

procedure TSeattleWebView2Host.ControllerCompleted(Code: HRESULT;
  const Controller: IUnknown);
var
  WebController: ICoreWebView2Controller;
  WebView: ICoreWebView2;
  VisibleCode: HRESULT;
begin
  TraceWebView2('controller callback HRESULT=0x' + IntToHex(Cardinal(Code), 8));
  FControllerHandler := nil;
  if (Code < 0) or not Supports(Controller, ICoreWebView2Controller, WebController) then
  begin
    if Code >= 0 then Code := E_NOINTERFACE;
    Fail(Code);
    Exit;
  end;
  Code := WebController.GetCoreWebView2(WebView);
  if Code < 0 then
  begin
    Fail(Code);
    Exit;
  end;
  FController := WebController;
  FWebView := WebView;
  FNavigationHandler := TNavigationHandler.Create(Self);
  Code := WebView.AddNavigationCompleted(
    FNavigationHandler as ICoreWebView2NavigationCompletedEventHandler,
    FNavigationToken);
  if Code < 0 then
  begin
    Fail(Code);
    Exit;
  end;
  FNavigationRegistered := True;
  FState := swsReady;
  TraceWebView2('controller ready');
  UpdateBounds;
  VisibleCode := WebController.SetIsVisible(True);
  TraceWebView2('set visible HRESULT=0x' + IntToHex(Cardinal(VisibleCode), 8));
  if FPendingUrl <> '' then Navigate(FPendingUrl);
  if Assigned(FOnReady) then FOnReady(Self);
end;

procedure TSeattleWebView2Host.UpdateBounds;
var
  Bounds: TRect;
  Controller: ICoreWebView2Controller;
  Code, VisibleCode: HRESULT;
  WindowVisible: Boolean;
begin
  if Supports(FController, ICoreWebView2Controller, Controller) then
  begin
    Bounds := ClientRect;
    WindowVisible := IsWindowVisible(Handle);
    Code := Controller.SetBounds(Bounds);
    TraceWebView2(Format('set bounds %d,%d-%d,%d handle=%d visible=%s HRESULT=0x%s',
      [Bounds.Left, Bounds.Top, Bounds.Right, Bounds.Bottom, Handle,
       BoolToStr(WindowVisible, True), IntToHex(Cardinal(Code), 8)]));
    Code := Controller.NotifyParentWindowPositionChanged;
    TraceWebView2('notify position HRESULT=0x' + IntToHex(Cardinal(Code), 8));
    VisibleCode := Controller.SetIsVisible(WindowVisible);
    TraceWebView2('sync visible=' + BoolToStr(WindowVisible, True) +
      ' HRESULT=0x' + IntToHex(Cardinal(VisibleCode), 8));
  end;
end;

procedure TSeattleWebView2Host.CMShowingChanged(var Message: TMessage);
begin
  inherited;
  UpdateBounds;
end;

procedure TSeattleWebView2Host.Resize;
begin
  inherited;
  UpdateBounds;
end;

function TSeattleWebView2Host.Navigate(const URL: string): Boolean;
var
  WebView: ICoreWebView2;
begin
  FNavigationSucceeded := False;
  FPendingUrl := URL;
  if not Supports(FWebView, ICoreWebView2, WebView) then
  begin
    Result := FState = swsCreating;
    Exit;
  end;
  Result := WebView.Navigate(PWideChar(URL)) >= 0;
  TraceWebView2('navigate accepted=' + BoolToStr(Result, True));
end;

function TSeattleWebView2Host.HasNavigated: Boolean;
begin
  Result := FNavigationSucceeded;
end;

procedure TSeattleWebView2Host.CloseWebView;
var
  Controller: ICoreWebView2Controller;
  WebView: ICoreWebView2;
begin
  if FEnvironmentHandler is TEnvironmentHandler then
    TEnvironmentHandler(FEnvironmentHandler).Detach;
  if FControllerHandler is TControllerHandler then
    TControllerHandler(FControllerHandler).Detach;
  if FNavigationHandler is TNavigationHandler then
    TNavigationHandler(FNavigationHandler).Detach;
  if FNavigationRegistered and Supports(FWebView, ICoreWebView2, WebView) then
    WebView.RemoveNavigationCompleted(FNavigationToken);
  FNavigationRegistered := False;
  FNavigationSucceeded := False;
  if Supports(FController, ICoreWebView2Controller, Controller) then Controller.Close;
  FWebView := nil;
  FController := nil;
  FEnvironmentHandler := nil;
  FControllerHandler := nil;
  FNavigationHandler := nil;
  FState := swsIdle;
end;

end.