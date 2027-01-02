package com.tokalot.app

/** Notices for the open-source parts bundled in the app (shown in Settings › About). */
object Licenses {
    const val TEXT = """whisper.cpp (on-device speech recognition)
https://github.com/ggml-org/whisper.cpp

MIT License

Copyright (c) 2023-2024 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.


EB Garamond (heading font)
Copyright 2017 The EB Garamond Project Authors (https://github.com/octaviopardo/EBGaramond12)
Licensed under the SIL Open Font License, Version 1.1: https://openfontlicense.org


Keyboard word list (English, from the Android Open Source Project's LatinIME dictionaries)
https://android.googlesource.com/platform/packages/inputmethods/LatinIME
Copyright (C) The Android Open Source Project
Licensed under the Apache License, Version 2.0: https://www.apache.org/licenses/LICENSE-2.0
Changed for Tokalot: converted to a word list, and everyday texting, app and tech words added.


Keyboard word ranks for conversation (FrequencyWords by Hermit Dave, from OpenSubtitles 2018)
https://github.com/hermitdave/FrequencyWords · https://opus.nlpl.eu/OpenSubtitles2018.php
Licensed under the Creative Commons Attribution-ShareAlike 4.0 International licence: https://creativecommons.org/licenses/by-sa/4.0/
Changed for Tokalot: turned into how common each word already in the keyboard's list is in conversation. That one file (keyboard/en_US_chat.txt) is shared under the same CC BY-SA 4.0 licence; the rest of Tokalot stays under the MIT licence.


Keyboard slang and chat words (Wiktionary, with FrequencyWords counts)
https://en.wiktionary.org · https://github.com/hermitdave/FrequencyWords
Licensed under the Creative Commons Attribution-ShareAlike 4.0 International licence: https://creativecommons.org/licenses/by-sa/4.0/
Changed for Tokalot: the words Wiktionary files as English slang, internet slang and spoken spellings that people also say in films and TV, minus typo look-alikes, names and crude words, with how common each is. That one file (keyboard/en_US_casual.txt), rebuilt monthly, is shared under the same CC BY-SA 4.0 licence; the rest of Tokalot stays under the MIT licence.


Keyboard language model (the next-word model from OpenSwipe, and the code that reads it)
https://github.com/itsdestin/openswipe
Models trained and released by Destin Moss via youcoded.ai, 2026.
The model (keyboard/en.nwp.bin) is licensed under the Open Data Commons Attribution License v1.0 (https://opendatacommons.org/licenses/by/1-0/) and Creative Commons Attribution 2.0 France (https://creativecommons.org/licenses/by/2.0/fr/). It was trained on FineWeb by Hugging Face (ODC-By 1.0; built from Common Crawl, whose terms of use also apply) and on sentences from Tatoeba (tatoeba.org, CC BY 2.0 FR); the Tatoeba contributors are listed in keyboard/en.nwp.CONTRIBUTORS.txt and the model's own notice is in keyboard/en.nwp.NOTICE.md, both inside the app. The model holds learned weights, never text.
Changed for Tokalot: the model file is used as released. Its reader (OpenSwipe's engine, MIT licence, Copyright 2026 Destin Moss) was ported from C++ to plain Kotlin, and a table of how likely the model finds each word in general (keyboard/en.nwp.usual) was worked out from the model.


Keyboard next-word suggestions (English sentences from Tatoeba)
https://tatoeba.org · https://tatoeba.org/en/terms_of_use
Sentences contributed by the Tatoeba community, licensed under Creative Commons Attribution 2.0 France: https://creativecommons.org/licenses/by/2.0/fr/ (some are CC0)
Changed for Tokalot: only counted, never copied. keyboard/en_US_pairs.txt.gz holds, for each common word, the words that most often follow it, with their counts turned into scores.


Swipe typing (adapted from FlorisBoard's StatisticalGlideTypingClassifier)
https://github.com/florisboard/florisboard
Copyright (C) The FlorisBoard Contributors
Licensed under the Apache License, Version 2.0: https://www.apache.org/licenses/LICENSE-2.0
Changed for Tokalot: ported to plain Kotlin, with word frequency and context in the ranking.


Sharper swipe typing (the swipe model from OpenSwipe, and the code that reads it)
https://github.com/itsdestin/openswipe · https://huggingface.co/youcoded/swipe-typing
Model trained and released by Destin Moss via youcoded.ai, 2026, on FUTO's swipe data.
Changed for Tokalot: the model file is used as released (keyboard/swipe.net.bin). Its reader was ported from C++ to plain Kotlin, and only scores words the keyboard already found.

MIT License

Copyright (c) 2026 Destin Moss · Copyright (c) 2025 FUTO (the swipe data)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.


PdfBox-Android (reading the text of PDFs for read aloud)
https://github.com/TomRoush/PdfBox-Android
Copyright (C) The Apache Software Foundation, and Tom Roush
Licensed under the Apache License, Version 2.0: https://www.apache.org/licenses/LICENSE-2.0


Emoji names and groups: unicode-emoji-json, and keywords: emojilib
https://github.com/muan/unicode-emoji-json · https://github.com/muan/emojilib

MIT License

Copyright (c) 2019 Mu-An Chiou (unicode-emoji-json) · Copyright (c) 2014 Mu-An Chiou (emojilib)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""
}
