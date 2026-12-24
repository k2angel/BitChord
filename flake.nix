{
  description = "BitChord (OpenSubsonic) Android development environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAllSystems = nixpkgs.lib.genAttrs systems;
      pkgsFor = system: import nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };
    in
    {
      devShells = forAllSystems (system:
        let
          pkgs = pkgsFor system;
          jdk = pkgs.jdk17;
          androidComposition = pkgs.androidenv.composeAndroidPackages {
            cmdLineToolsVersion = "latest";
            platformToolsVersion = "latest";
            buildToolsVersions = [ "35.0.0" "36.0.0" "37.0.0" ];
            platformVersions = [ "35" "36" "37.0" ];
            cmakeVersions = [ "3.22.1" ];
            includeCmake = true;
            includeEmulator = false;
            includeSystemImages = false;
            includeNDK = true;
            ndkVersions = [ "27.0.12077973" ];
            includeSources = false;
          };
          androidSdk = androidComposition.androidsdk;
          platformTools = androidComposition.platform-tools;
          aapt2 = "${androidSdk}/libexec/android-sdk/build-tools/37.0.0/aapt2";
        in
        { default = pkgs.mkShell {
          name = "bitchord-android";
          packages = [
            androidSdk
            platformTools
            jdk
            pkgs.gradle
            pkgs.git
            pkgs.python3
          ];
          JAVA_HOME = jdk.home;
          ANDROID_HOME = "${androidSdk}/libexec/android-sdk";
          ANDROID_SDK_ROOT = "${androidSdk}/libexec/android-sdk";
          GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${aapt2}";
          shellHook = ''
            # Keep Gradle/SDK writes inside the workspace and point AGP at the
            # Nix-provided SDK without requiring a checked-in local.properties.
            if [ "$(cat local.properties 2>/dev/null)" != "sdk.dir=$ANDROID_HOME" ]; then
              printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
            fi
            echo "BitChord dev shell: $(java -version 2>&1 | head -1)"
            echo "ANDROID_HOME=$ANDROID_HOME"
          '';
        }; });
    };
}
