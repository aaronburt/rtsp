#define AppVersion "0.1.0"
[Setup]
AppId={{52C8C7F6-5683-4AFB-A3FB-9E224E68DAE4}
AppName=RTSP
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\RTSP
DefaultGroupName=RTSP
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.22000
OutputDir=output
OutputBaseFilename=RTSP-Windows-x64-Preview
Compression=lzma2/fast
SolidCompression=yes

[Files]
Source: "..\build\compose\binaries\main\app\RTSP\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\..\LICENSE"; DestDir: "{app}"; DestName: "LICENSE-RTSP.txt"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\RTSP"; Filename: "{app}\RTSP.exe"
