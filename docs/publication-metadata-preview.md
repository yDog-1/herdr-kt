# Preview publication metadata

Set `-PreleaseDocs=true` when building a versioned distribution to attach the Dokka HTML reference as a `javadoc` JAR to each Maven publication. The default leaves documentation generation out of snapshot smoke builds. The root sources JAR includes common sources; platform publications retain their existing sources JARs.

For a local candidate, pass `-PreleaseVersion=<version>`, `-PreleaseRepository=<directory>`, and `-PreleaseDocs=true` to `publishAllPublicationsToReleaseTestRepository`. Check the resulting repository with `python3 scripts/release/tests/publication-metadata.py <directory>`. Add `-Pandroid=true` and an Android SDK to include Android.

The POM identifies the unofficial SDK, its Apache-2.0 license, source repository, and repository owner. The developer name and profile are from [the GitHub owner profile](https://github.com/yDog-1). The metadata follows the [Central requirements](https://central.sonatype.org/publish/requirements/); it does not select public coordinates or authorize publication. Signing, namespace verification, release upload, and the remaining project release and licensing checks are separate work. Android AAR packaging and license/NOTICE contents require independent verification.
