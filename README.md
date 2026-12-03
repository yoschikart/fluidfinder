# FluidFinder

Fabric client mod project.

## Source layout
- `src/main/java/de/loch/fluidfinder/FluidFinderMod.java`
- `src/main/resources/fabric.mod.json`
- `src/main/resources/assets/fluidfinder/lang/`

## Build
Use a Java 25 environment and run `gradle build` from the project directory.
The resulting mod JAR is normally created in `build/libs/`.

Note: the project configuration is based on the versions supplied with the project.
A successful build still needs to be verified in GitHub Actions or a local Gradle environment.
