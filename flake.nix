{
  description = "Development environments for herdr-kt";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-26.11";

  outputs =
    { nixpkgs, ... }:
    let
      inherit (nixpkgs) lib;
      eachSystem = lib.genAttrs [
        "x86_64-linux"
        "aarch64-linux"
        "aarch64-darwin"
      ];
      pkgsFor = system: nixpkgs.legacyPackages.${system};
    in
    {
      devShells = eachSystem (
        system:
        let
          pkgs = pkgsFor system;
          tools = {
            packages = with pkgs; [
              git
              jdk17
              (python3.withPackages (pythonPackages: [
                pythonPackages.pyyaml
                pythonPackages.jsonschema
              ]))
              nixfmt
              openssh
              pre-commit
              statix
            ];
            JAVA_HOME = pkgs.jdk17.home;
          };
        in
        {
          default = pkgs.mkShell tools;
        }
        // lib.optionalAttrs (system == "x86_64-linux") {
          android =
            let
              buildTools = "36.0.0";
              # Enter this shell only if you accept the terms linked in README.md.
              androidPkgs = import nixpkgs {
                inherit system;
                config = {
                  android_sdk.accept_license = true;
                  allowUnfree = true;
                };
              };
              android = androidPkgs.androidenv.composeAndroidPackages {
                platformVersions = [ "36" ];
                buildToolsVersions = [ buildTools ];
                includeCmake = false;
                includeEmulator = true;
                includeSystemImages = true;
                systemImageTypes = [ "default" ];
                abiVersions = [ "x86_64" ];
              };
              sdk = "${android.androidsdk}/libexec/android-sdk";
            in
            pkgs.mkShell (
              tools
              // {
                packages = tools.packages ++ [ android.androidsdk ];
                ANDROID_HOME = sdk;
                ANDROID_SDK_ROOT = sdk;
                shellHook = ''
                  export GRADLE_OPTS="''${GRADLE_OPTS:+$GRADLE_OPTS }-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/${buildTools}/aapt2"
                '';
              }
            );
        }
      );

      formatter = eachSystem (system: (pkgsFor system).nixfmt);

      checks = eachSystem (
        system:
        let
          pkgs = pkgsFor system;
        in
        {
          nix-style =
            pkgs.runCommand "herdr-kt-nix-style"
              {
                nativeBuildInputs = [
                  pkgs.nixfmt
                  pkgs.statix
                ];
              }
              ''
                nixfmt --check ${./flake.nix}
                statix check ${./flake.nix}
                touch "$out"
              '';
        }
      );
    };
}
