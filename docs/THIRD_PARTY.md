# Third-party components

PaperJoin uses the Java LibreOfficeKit wrapper and Android native runtime from LibreOffice Viewer **26.2.6.3**, distributed as official F-Droid builds. LibreOffice source is primarily licensed under MPL-2.0; the source packages below include the applicable license and third-party notices. The redistributed runtime is built from these ABI-specific source packages:

- [arm64-v8a build 131](https://f-droid.org/repo/org.documentfoundation.libreoffice_131_src.tar.gz)
- [armeabi-v7a build 130](https://f-droid.org/repo/org.documentfoundation.libreoffice_130_src.tar.gz)
- [x86_64 build 129](https://f-droid.org/repo/org.documentfoundation.libreoffice_129_src.tar.gz)
- [x86 build 128](https://f-droid.org/repo/org.documentfoundation.libreoffice_128_src.tar.gz)

The package and license metadata are available on the [F-Droid LibreOffice Viewer page](https://f-droid.org/packages/org.documentfoundation.libreoffice/). PaperJoin's build script downloads those APKs over HTTPS, verifies their pinned SHA-256 values, and packages only LibreOffice's shared assets and native libraries. LibreOfficeKit Java wrapper files retain their upstream MPL-2.0 notices. The [MPL-2.0 text](licenses/MPL-2.0.txt), [F-Droid LibreOffice Viewer page](https://f-droid.org/packages/org.documentfoundation.libreoffice/), and [LibreOffice licensing information](https://www.libreoffice.org/about-us/licenses/) are included for reference.

PDFBox-Android and ML Kit are separately distributed dependencies; their upstream licenses and notices remain in their respective packages.
