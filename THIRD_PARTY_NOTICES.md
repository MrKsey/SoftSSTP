# Third-party notices

SoftSSTP is released under the GNU General Public License v3.0; see
[`LICENSE`](LICENSE). The components below keep their own licenses.

## sstp_flutter

Copyright 2023 Navid Shokoufeh

BSD 3-Clause License. The full text is in
[`sstp_flutter/LICENSE`](sstp_flutter/LICENSE).

## Open-SSTP-Client

Copyright (c) 2019 KOBAYASHI Ittoku

The SSTP, PPP and TLS protocol engine used by `sstp_flutter` comes from
[kittoku/Open-SSTP-Client](https://github.com/kittoku/Open-SSTP-Client), which is
released under the MIT License:

```
MIT License

Copyright (c) 2019 KOBAYASHI Ittoku

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## SoftEther Android Module

Copyright 2024 Hoang Rio (hoang-rio)

The vendored SoftEther client in `softether_flutter` comes from
[hoang-rio/SoftEther-Android-Module](https://github.com/hoang-rio/SoftEther-Android-Module)
and is licensed under the GNU General Public License, version 3 (GPLv3). The
copy is modified for SoftSSTP. The license text is in
[`softether_flutter/LICENSE`](softether_flutter/LICENSE) and
[`softether_flutter/LICENSE.GPLv3.txt`](softether_flutter/LICENSE.GPLv3.txt);
the attribution is in [`softether_flutter/NOTICE`](softether_flutter/NOTICE).

## OpenSSL

Copyright The OpenSSL Project Authors

OpenSSL is built from source for the SoftEther client and is licensed under the
Apache License, Version 2.0. The submodule is pinned in `.gitmodules` to the
OpenSSL 3.5.10 LTS release; the license text is in
[`softether_flutter/android/src/main/cpp/openssl/LICENSE.txt`](softether_flutter/android/src/main/cpp/openssl/LICENSE.txt).

## Flutter

Copyright 2014 The Flutter Authors

The Flutter SDK and the Flutter engine are licensed under the BSD 3-Clause
License. The SDK is a build tool and is not vendored in this repository.
