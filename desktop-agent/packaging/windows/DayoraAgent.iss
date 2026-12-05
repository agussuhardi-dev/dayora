[Setup]
AppId=dev.agussuhardi.dayora.agent
AppName=Dayora Agent
AppVersion=0.1.0
DefaultDirName={localappdata}\Programs\Dayora Agent
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
UninstallDisplayName=Dayora Agent
OutputDir=..\..\target\installers
OutputBaseFilename=Dayora-Agent-Windows-x64
CloseApplications=yes

[Files]
Source: "..\..\target\release\dayora-agent.exe"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{userprograms}\Dayora Agent"; Filename: "{app}\dayora-agent.exe"; WorkingDir: "{app}"
