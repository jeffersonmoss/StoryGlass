# Third-party notices

## FrogReader MOBI decoder

The files under `app/src/main/java/com/storyglass/narration/importer/mobi/` are adapted from
FrogReader commit `c5e1c1e34e4fcdaeb31b2f3a6b03fb83bcbdc6cd`.

MIT License

Copyright (c) 2026 KNITIPKA

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
associated documentation files (the "Software"), to deal in the Software without restriction,
including without limitation the rights to use, copy, modify, merge, publish, distribute,
sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or
substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT
OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## jsoup

StoryGlass uses jsoup under the MIT License. Copyright (c) 2009-2026 Jonathan Hedley and jsoup
contributors. See <https://jsoup.org/license>.

## Gradle wrapper

The Gradle 8.9 wrapper files are supplied under the Apache License 2.0.
The [license](gradle/wrapper/LICENSE) and [notice](gradle/wrapper/NOTICE)
are copied from the pinned Gradle distribution. Its list of components
describes the distribution the wrapper downloads. It does not establish
a project-wide license for StoryGlass.

## Princeton WordNet 3.0

The offline [English dictionary](app/src/main/assets/english.sgd) includes WordNet senses and adds inflection aliases. The [full WordNet license](app/src/main/assets/English%20dictionary%20license.txt) ships in the APK. See the [rebuild script](../scripts/build_english_dictionary.py).
