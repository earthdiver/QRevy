# Text matrix templates

English | [Japanese](README.ja.md)

Use these templates to copy a damaged QR code's cells by hand and import them into QRevy. Each character stands for one cell (called a module in the QR code standard).

1. Choose `version-NN.txt` for the QR code's version (1–40). For example, version 3 uses [version-03.txt](version-03.txt), a 29 × 29 grid. The side length is `17 + 4 × version` cells.
2. Turn the QR code so that its three large square finder patterns (shown as **Finder** in the app) are at the top left, top right, and bottom left. Enter rows from top to bottom and cells from left to right.
3. Replace `?` with `0` or `1` where you can read the cells. Leave uncertain cells as `?`.
4. Save the file and open it with **Import text matrix** or **TXT matrix** in the Android app, or with **TXT matrix** in QRevy PWA. Check the orientation. If no Finder role was assigned automatically, assign at least one in the repair settings. See the [User Guide](../../docs/USER_GUIDE.en.md) or the [QRevy PWA User Guide](../../webApp/docs/USER_GUIDE.en.md).

| Character | Meaning |
| --- | --- |
| `0` | White cell |
| `1` | Black cell |
| `?` | Unknown cell |
| `*` | Unknown cell to try first as `0` and `1` (priority search). See the User Guide for which cells can be marked and how many |

Cells whose values are fixed by the version, such as the finder patterns, are already filled in. Format information and the data area, including error-correction data, are left as `?` because their values differ from code to code. Fill in the cells you can read before importing.

Keep the number of rows and the length of each row unchanged. Use only the four characters above and line breaks: no spaces, headings, blank lines, or the white margin around the code (quiet zone). Line breaks can be LF (Unix style) or CRLF (Windows style), with at most one line break at the end of the file.
