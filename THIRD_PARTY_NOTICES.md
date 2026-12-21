# Third-party notices

Browser distribution dependencies are listed in [PWA third-party notices](webApp/THIRD_PARTY_NOTICES.md).

This project uses the following third-party components.

> **Release-audit note:** The entries below cover direct runtime dependencies and known test dependencies in this source tree. Android/Gradle may resolve additional transitive runtime artifacts. Before distributing an APK/AAB, generate the actual `releaseRuntimeClasspath` and reconcile every resolved artifact and required NOTICE/license text. `scripts/release-audit.sh` and CI produce that dependency report; this hand-maintained file must not be treated as exhaustive until that gate has passed.

## Runtime dependencies included in the Android application

### ZXing-C++ Android 3.2.2

- Artifact: `io.github.zxing-cpp:android:3.2.2`
- License: Apache License 2.0
- Upstream: https://github.com/zxing-cpp/zxing-cpp/tree/v3.2.2
- Used offline for ordinary QR reading and candidate QR boundaries; native decoded text is not accepted as evidence for a repair candidate.
- Android wrapper copyright: 2021 Axel Waggershauser; core contributors retain their upstream copyrights.
- Packaged native ABIs: arm64-v8a, armeabi-v7a, x86, x86_64.
- Published dependencies: CameraX core 1.6.2 and Kotlin stdlib 2.4.20, resolved to this app's existing newer versions.
- The published AAR includes JNI consumer keep rules. Its reader-only build disables barcode writers.
- Apache License 2.0 is available in the app's license screen and at `licenses/Apache-2.0.txt`.

### ZXing core 3.5.4

- Artifact: `com.google.zxing:core:3.5.4`
- License: Apache License 2.0
- Upstream: https://github.com/zxing/zxing

ZXing upstream NOTICE (release `zxing-3.5.4`):

> NOTICES FOR BARCODE4J
>
> Barcode4J
> Copyright 2002-2010 Jeremias Märki
> Copyright 2005-2006 Dietmar Bürkle
>
> Portions of this software were contributed under section 5 of the
> Apache License. Contributors are listed under:
> http://barcode4j.sourceforge.net/contributors.html
>
> NOTICES FOR JCOMMANDER
>
> Copyright 2010 Cedric Beust cedric@beust.com

### AndroidX

- Artifacts: `androidx.activity:activity-ktx`, `androidx.core:core`, `androidx.exifinterface:exifinterface`, `androidx.camera:*`, and transitive AndroidX components including `androidx.lifecycle:*` and `androidx.savedstate:*`
- License: Apache License 2.0
- Upstream: https://github.com/androidx/androidx

A copy of Apache License 2.0 is included at `licenses/Apache-2.0.txt`.

### Kotlin / Kotlin Multiplatform 2.5.0

- Component: Kotlin standard/native runtime and Kotlin Multiplatform framework output used by `shared`
- License: Apache License 2.0
- Upstream: https://github.com/JetBrains/kotlin
- Kotlin/Native runtime code may be included in `QRRepairCore.xcframework`.

A copy of Apache License 2.0 is included at `licenses/Apache-2.0.txt`.

### Kotlinx Coroutines 1.9.0

- Artifacts: `org.jetbrains.kotlinx:kotlinx-coroutines-core`, `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm`, `org.jetbrains.kotlinx:kotlinx-coroutines-android`
- License: Apache License 2.0
- Upstream: https://github.com/Kotlin/kotlinx.coroutines/tree/1.9.0
- Scope: transitive runtime dependencies of AndroidX components.
- License copy: `licenses/Apache-2.0.txt`

Upstream [NOTICE](https://github.com/Kotlin/kotlinx.coroutines/blob/1.9.0/license/NOTICE.txt):

> kotlinx.coroutines library.
> Copyright 2016-2024 JetBrains s.r.o and contributors

### Kotlinx AtomicFU 0.28.0

- Artifacts: `org.jetbrains.kotlinx:atomicfu`, `org.jetbrains.kotlinx:atomicfu-jvm`
- License: Apache License 2.0
- Upstream: https://github.com/Kotlin/kotlinx-atomicfu/tree/0.28.0
- Scope: transitive runtime dependencies of AndroidX components.
- License copy: `licenses/Apache-2.0.txt`

Upstream [NOTICE](https://github.com/Kotlin/kotlinx-atomicfu/blob/0.28.0/license/NOTICE.txt):

> kotlinx.atoimcfu library.
> Copyright 2017 JetBrains s.r.o and respective authors and developers

### Kotlinx Serialization 1.7.3

- Artifacts: `org.jetbrains.kotlinx:kotlinx-serialization-core`, `org.jetbrains.kotlinx:kotlinx-serialization-core-jvm`
- License: Apache License 2.0
- Upstream: https://github.com/Kotlin/kotlinx.serialization/tree/v1.7.3
- Scope: transitive runtime dependency of AndroidX SavedState.
- License copy: `licenses/Apache-2.0.txt`

Upstream [NOTICE](https://github.com/Kotlin/kotlinx.serialization/blob/v1.7.3/license/NOTICE.txt):

> kotlinx.serialization library.
> Copyright 2017-2019 JetBrains s.r.o and respective authors and developers

## Build/test-only dependencies

### Robolectric 4.17

- Artifact: `org.robolectric:robolectric:4.17`
- License: primarily MIT License; a subset of upstream files is Apache License 2.0
- Upstream: https://github.com/robolectric/robolectric
- Scope: Android unit tests only; it is not packaged into the application APK/AAB.
- License copies: `licenses/MIT-Robolectric.txt`, `licenses/Apache-2.0.txt`

Robolectric has transitive test dependencies with their own license obligations. The resolved test dependency graph must be reviewed separately when test artifacts or source distributions are published.

### JUnit 4.13.2

- Artifact: `junit:junit:4.13.2`
- License: Eclipse Public License 1.0
- Upstream license: https://junit.org/junit4/license.html
- Scope: unit tests only; it is not packaged into the application APK/AAB.
- License copy: `licenses/EPL-1.0.txt`

### Hamcrest Core 1.3

- Artifact: `org.hamcrest:hamcrest-core:1.3` (transitive test dependency of JUnit 4.13.2)
- License: BSD 3-Clause / New BSD License
- Scope: unit tests only; it is not packaged into the application APK/AAB.
- License copy: `licenses/BSD-3-Clause-Hamcrest.txt`

### Gradle Wrapper/bootstrap

Gradle-generated wrapper scripts and wrapper components are licensed under Apache License 2.0. The repository pins Gradle 9.9.3 and verifies the official distribution SHA-256 before bootstrapping.

### Synthetic example verifier

- Scope: the standalone JVM tool in `scripts/example-harness`; it is not packaged into the application APK/AAB or shared framework.
- ZXing core 3.5.4 and Kotlin stdlib 2.4.21 use the Apache License 2.0; their notices are covered above.
- Gson 2.13.1 (`com.google.code.gson:gson`) uses the [Apache License 2.0](https://github.com/google/gson/blob/gson-parent-2.13.1/LICENSE).
- Its transitive Error Prone annotations 2.38.0 (`com.google.errorprone:error_prone_annotations`) use the [Apache License 2.0](https://github.com/google/error-prone/blob/v2.38.0/COPYING).
- Kotlin stdlib's transitive JetBrains annotations 13.0 (`org.jetbrains:annotations`) use the Apache License 2.0.
- License copy: `licenses/Apache-2.0.txt`. Resolved runtime artifacts are pinned in the tool's `gradle.lockfile`.

## QR Code trademark

“QR Code” is a registered trademark of DENSO WAVE INCORPORATED. This project is not affiliated with or endorsed by DENSO WAVE INCORPORATED.

## Reference material

The recovery approach was informed by Robert Xiao's write-up “MMA CTF 2015 - QR Code Recovery”. The project does not reproduce the article text or images and implements the recovery logic independently in Kotlin.

The blur-corrected cell reading was informed by Zeng et al., “Decoding Motion-Blurred QR Codes: Motion-Parameter Error Tolerance and Model-Based Recovery” (arXiv:2610.34788). The project does not reproduce the paper's text, figures, or code and implements its uniform-blur reading independently in Kotlin.

## ZXing-C++ bundled conversion code and native runtime notices

ZXing-C++ bundled libzueci
Copyright (C) 2022-2026 gitlost
SPDX-License-Identifier: BSD-3-Clause

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

Redistributions of source code must retain the above copyright notice, this list of
conditions and the following disclaimer. Redistributions in binary form must reproduce
the above copyright notice, this list of conditions and the following disclaimer in
the documentation and/or other materials provided with the distribution.

Neither the name of the copyright holder nor the names of its contributors may be used to endorse
or promote products derived from this software without specific prior written
permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY
EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES
OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT
SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT,
INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED
TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR
BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY
WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH
DAMAGE.


UTF-8 conversion notices from bundled zueci.c:

Copyright (c) 2008-2009 Bjoern Hoehrmann <bjoern@hoehrmann.de>

        Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
        documentation files (the "Software"), to deal in the Software without restriction, including without
        limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the
        Software, and to permit persons to whom the Software is furnished to do so, subject to the following
        conditions:

        The above copyright notice and this permission notice shall be included in all copies or substantial portions
        of the Software.

        See https://bjoern.hoehrmann.de/utf-8/decoder/dfa/ for details.

LLVM libc++ runtime license (Apache-2.0 with LLVM exceptions and legacy notices):

==============================================================================
The LLVM Project is under the Apache License v2.0 with LLVM Exceptions:
==============================================================================

                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

    TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

    1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

    2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

    3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

    4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

    5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

    6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

    7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

    8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

    9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

    END OF TERMS AND CONDITIONS

    APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

    Copyright [yyyy] [name of copyright owner]

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.


---- LLVM Exceptions to the Apache 2.0 License ----

As an exception, if, as a result of your compiling your source code, portions
of this Software are embedded into an Object form of such source code, you
may redistribute such embedded portions in such Object form without complying
with the conditions of Sections 4(a), 4(b) and 4(d) of the License.

In addition, if you combine or link compiled forms of this Software with
software that is licensed under the GPLv2 ("Combined Software") and if a
court of competent jurisdiction determines that the patent provision (Section
3), the indemnity provision (Section 9) or other Section of the License
conflicts with the conditions of the GPLv2, you may retroactively and
prospectively choose to deem waived or otherwise exclude such Section(s) of
the License, but only in their entirety and only with respect to the Combined
Software.

==============================================================================
Software from third parties included in the LLVM Project:
==============================================================================
The LLVM Project contains third party software which is under different license
terms. All such code will be identified clearly using at least one of two
mechanisms:
1) It will be in a separate directory tree with its own `LICENSE.txt` or
   `LICENSE` file at the top containing the specific license and restrictions
   which apply to that software, or
2) It will contain specific license and restriction terms at the top of every
   file.

==============================================================================
Legacy LLVM License (https://llvm.org/docs/DeveloperPolicy.html#legacy):
==============================================================================

The libc++ library is dual licensed under both the University of Illinois
"BSD-Like" license and the MIT license.  As a user of this code you may choose
to use it under either license.  As a contributor, you agree to allow your code
to be used under both.

Full text of the relevant licenses is included below.

==============================================================================

University of Illinois/NCSA
Open Source License

Copyright (c) 2009-2019 by the contributors listed in CREDITS.TXT

All rights reserved.

Developed by:

    LLVM Team

    University of Illinois at Urbana-Champaign

    http://llvm.org

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal with
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies
of the Software, and to permit persons to whom the Software is furnished to do
so, subject to the following conditions:

    * Redistributions of source code must retain the above copyright notice,
      this list of conditions and the following disclaimers.

    * Redistributions in binary form must reproduce the above copyright notice,
      this list of conditions and the following disclaimers in the
      documentation and/or other materials provided with the distribution.

    * Neither the names of the LLVM Team, University of Illinois at
      Urbana-Champaign, nor the names of its contributors may be used to
      endorse or promote products derived from this Software without specific
      prior written permission.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.  IN NO EVENT SHALL THE
CONTRIBUTORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS WITH THE
SOFTWARE.

==============================================================================

Copyright (c) 2009-2014 by the contributors listed in CREDITS.TXT

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
