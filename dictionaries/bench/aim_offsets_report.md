# Aim offsets, held-out sentences

static 0.1 key heights; learning {'cols': 2, 'k_row': 10.0, 'k_band': 30.0}; users (seeds) (11, 12, 13, 14, 15, 16); biased = lands 0.15-0.3 key heights low and toward the thumb, centred = no offset.

Cells: word accuracy % (false corrections = the right letters were typed and the keyboard changed them).

| set | users | tap sigma | shipped 2.3.1 | HeliBoard tpc (decoder only) | static | static + learned (200 taps) |
|---|---|---|---|---|---|---|
| English news | biased | 0.2 | 98.33 (51) | 98.38 (58) | 98.83 (66) | 98.98 (73) |
| English news | biased | 0.3 | 93.87 (29) | 94.31 (30) | 95.44 (36) | 96.05 (41) |
| English news | biased | 0.4 | 81.43 (6) | 83.81 (8) | 86.14 (13) | 88.63 (22) |
| English news | centred | 0.2 | 99.21 (67) | 99.21 (68) | 99.18 (68) | 99.18 (68) |
| English news | centred | 0.3 | 96.65 (43) | 96.63 (43) | 96.45 (40) | 96.41 (39) |
| English news | centred | 0.4 | 89.16 (18) | 88.91 (17) | 88.81 (15) | 88.91 (18) |
| English chat | biased | 0.2 | 99.15 (0) | 99.18 (0) | 99.73 (0) | 99.80 (0) |
| English chat | biased | 0.3 | 94.80 (0) | 95.51 (0) | 96.56 (0) | 97.72 (0) |
| English chat | biased | 0.4 | 84.42 (0) | 86.36 (0) | 88.91 (0) | 90.54 (0) |
| English chat | centred | 0.2 | 99.83 (0) | 99.83 (0) | 99.76 (0) | 99.73 (0) |
| English chat | centred | 0.3 | 97.82 (0) | 97.76 (0) | 97.55 (0) | 97.65 (0) |
| English chat | centred | 0.4 | 91.53 (0) | 91.53 (0) | 91.29 (0) | 90.58 (0) |
| Hinglish tweets (PHINC) | biased | 0.2 | 96.19 (105) | 96.26 (112) | 97.05 (124) | 97.45 (142) |
| Hinglish tweets (PHINC) | biased | 0.3 | 88.36 (52) | 89.08 (57) | 90.33 (73) | 91.11 (92) |
| Hinglish tweets (PHINC) | biased | 0.4 | 74.05 (28) | 76.49 (27) | 78.36 (33) | 80.01 (47) |
| Hinglish tweets (PHINC) | centred | 0.2 | 97.92 (127) | 97.92 (126) | 97.85 (127) | 97.78 (125) |
| Hinglish tweets (PHINC) | centred | 0.3 | 91.96 (83) | 91.95 (82) | 91.75 (79) | 91.74 (82) |
| Hinglish tweets (PHINC) | centred | 0.4 | 81.27 (40) | 81.10 (40) | 80.67 (38) | 80.45 (41) |
| Hinglish chat (CMU DoG) | biased | 0.2 | 97.47 (125) | 97.63 (125) | 98.24 (145) | 98.57 (146) |
| Hinglish chat (CMU DoG) | biased | 0.3 | 90.92 (60) | 91.76 (57) | 92.76 (78) | 93.56 (88) |
| Hinglish chat (CMU DoG) | biased | 0.4 | 78.72 (24) | 81.00 (24) | 82.77 (34) | 84.43 (38) |
| Hinglish chat (CMU DoG) | centred | 0.2 | 98.58 (147) | 98.62 (140) | 98.58 (138) | 98.51 (150) |
| Hinglish chat (CMU DoG) | centred | 0.3 | 94.00 (86) | 94.06 (80) | 94.00 (76) | 93.83 (89) |
| Hinglish chat (CMU DoG) | centred | 0.4 | 85.00 (39) | 84.77 (37) | 84.62 (37) | 84.67 (38) |

Words whose letters were typed right (the key under each finger, before any correction), and false corrections per
such word; biased users, tap sigma 0.3, the same users:

| set | variant | word acc | words typed right | false corrections | per typed-right word |
|---|---|---|---|---|---|
| English news | shipped 2.3.1 | 93.87% | 6155 of 14346 | 29 | 0.47% |
| English news | static | 95.44% | 7753 | 36 | 0.46% |
| English news | static + learned | 96.05% | 8860 | 41 | 0.46% |
| Hinglish tweets (PHINC) | shipped 2.3.1 | 88.36% | 4874 of 10422 | 52 | 1.07% |
| Hinglish tweets (PHINC) | static | 90.33% | 6109 | 73 | 1.19% |
| Hinglish tweets (PHINC) | static + learned | 91.11% | 6854 | 92 | 1.34% |

False corrections rise in count because far more words are typed right to begin with; per typed-right word the rate
is flat in English and up 0.27 points in Hinglish.
