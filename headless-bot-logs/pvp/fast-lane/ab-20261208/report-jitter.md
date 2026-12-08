# Fast lane A/B: paper vs inprocess

95% intervals in brackets. Differences are inprocess minus paper; rate ratios are inprocess over paper.

## Fights per hour (wall clock)

`matches / s` is matches over wall seconds; `game s` is the academy's own cell time, which follows the server clock (game time on a lockstep server).

| Kit | paper matches / s | paper game s | paper /h | inprocess matches / s | inprocess game s | inprocess /h | ratio |
|---|---|---|---|---|---|---|---|
| axe | 60 / 103 | 102 | 2099 [1630, 2704] | 60 / 12 | 94 | 18000 [13976, 23183] | 8.58 [6.00, 12.26] |
| ranked:pot | 60 / 1826 | 1826 | 118 [92, 152] | 60 / 162 | 1823 | 1330 [1033, 1713] | 11.24 [7.86, 16.08] |
| ranked:smp | 60 / 690 | 690 | 313 [243, 403] | 60 / 64 | 741 | 3364 [2612, 4333] | 10.74 [7.51, 15.36] |
| sword | 60 / 87 | 85 | 2494 [1937, 3212] | 60 / 16 | 89 | 13416 [10417, 17279] | 5.38 [3.76, 7.69] |
| uhc | 60 / 282 | 282 | 765 [594, 986] | 60 / 30 | 290 | 7176 [5572, 9242] | 9.38 [6.56, 13.41] |
| **all** | 300 / 2987 | | 362 [323, 405] | 300 / 285 | | 3792 [3386, 4246] | 10.49 [8.94, 12.31] |

## Outcomes

| Kit | paper decided | inprocess decided | difference | paper timeouts | inprocess timeouts |
|---|---|---|---|---|---|
| axe | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |
| ranked:pot | 1/60 0.02 [0.00, 0.09] | 0/60 0.00 [0.00, 0.06] | -0.02 [-0.09, 0.05] (not significant) | 59 | 60 |
| ranked:smp | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |
| sword | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |
| uhc | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |

## Fight value (CombatOutcome acs-fight, one record per bot per fight)

`margin` is |score| (how one-sided a fight was, in health bars), `dealt` the foe health taken (`foes`), `ticks` the fight length, `least` the lowest own health. `score` itself sums to zero over the two sides.

| Kit | n paper | paper margin | n inprocess | inprocess margin | difference |
|---|---|---|---|---|---|
| axe | 120 | 0.254 [0.225, 0.283] | 120 | 0.271 [0.243, 0.299] | 0.017 [-0.023, 0.057] (not significant) |
| ranked:pot | 120 | 0.121 [0.105, 0.137] | 117 | 0.133 [0.115, 0.150] | 0.012 [-0.012, 0.036] (not significant) |
| ranked:smp | 120 | 0.146 [0.129, 0.164] | 117 | 0.184 [0.161, 0.208] | 0.038 [0.009, 0.067] |
| sword | 120 | 0.244 [0.227, 0.261] | 118 | 0.263 [0.228, 0.297] | 0.018 [-0.020, 0.057] (not significant) |
| uhc | 120 | 0.607 [0.551, 0.663] | 120 | 0.531 [0.478, 0.584] | -0.075 [-0.152, 0.002] (not significant) |

| Kit | n paper | paper dealt | n inprocess | inprocess dealt | difference |
|---|---|---|---|---|---|
| axe | 120 | 0.867 [0.836, 0.898] | 120 | 0.860 [0.829, 0.892] | -0.007 [-0.051, 0.037] (not significant) |
| ranked:pot | 120 | 0.377 [0.351, 0.403] | 117 | 0.362 [0.340, 0.384] | -0.015 [-0.049, 0.019] (not significant) |
| ranked:smp | 120 | 0.922 [0.904, 0.940] | 117 | 0.905 [0.882, 0.929] | -0.016 [-0.046, 0.013] (not significant) |
| sword | 120 | 0.875 [0.850, 0.899] | 118 | 0.868 [0.834, 0.902] | -0.006 [-0.048, 0.036] (not significant) |
| uhc | 120 | 0.694 [0.627, 0.761] | 120 | 0.727 [0.666, 0.787] | 0.033 [-0.058, 0.123] (not significant) |

| Kit | n paper | paper ticks | n inprocess | inprocess ticks | difference |
|---|---|---|---|---|---|
| axe | 120 | 76.2 [73.4, 79.1] | 120 | 71.5 [68.4, 74.5] | -4.8 [-9.0, -0.6] |
| ranked:pot | 120 | 2397.8 [2395.1, 2400.6] | 117 | 2399.0 [2399.0, 2399.0] | 1.2 [-1.6, 3.9] (not significant) |
| ranked:smp | 120 | 836.9 [781.4, 892.4] | 117 | 902.0 [834.5, 969.4] | 65.1 [-22.3, 152.5] (not significant) |
| sword | 120 | 54.0 [52.1, 56.0] | 118 | 64.9 [61.8, 67.9] | 10.8 [7.2, 14.5] |
| uhc | 120 | 305.8 [280.7, 330.9] | 120 | 323.9 [299.5, 348.2] | 18.1 [-16.9, 53.0] (not significant) |

| Kit | n paper | paper least | n inprocess | inprocess least | difference |
|---|---|---|---|---|---|
| axe | 120 | 0.162 [0.138, 0.185] | 120 | 0.185 [0.163, 0.207] | 0.024 [-0.008, 0.056] (not significant) |
| ranked:pot | 120 | 0.372 [0.365, 0.378] | 117 | 0.380 [0.378, 0.382] | 0.008 [0.001, 0.015] |
| ranked:smp | 120 | 0.025 [0.021, 0.030] | 117 | 0.025 [0.022, 0.029] | 0.000 [-0.005, 0.006] (not significant) |
| sword | 120 | 0.162 [0.150, 0.174] | 118 | 0.177 [0.158, 0.196] | 0.015 [-0.008, 0.038] (not significant) |
| uhc | 120 | 0.263 [0.220, 0.306] | 120 | 0.235 [0.195, 0.274] | -0.028 [-0.087, 0.030] (not significant) |

| Kit | n paper | paper score | n inprocess | inprocess score | difference |
|---|---|---|---|---|---|
| axe | 120 | -0.003 [-0.057, 0.051] | 120 | -0.002 [-0.058, 0.054] | 0.001 [-0.077, 0.079] (not significant) |
| ranked:pot | 120 | 0.007 [-0.020, 0.034] | 117 | 0.001 [-0.029, 0.031] | -0.006 [-0.046, 0.034] (not significant) |
| ranked:smp | 120 | 0.000 [-0.031, 0.032] | 117 | -0.001 [-0.042, 0.040] | -0.001 [-0.053, 0.050] (not significant) |
| sword | 120 | 0.001 [-0.047, 0.048] | 118 | -0.000 [-0.059, 0.058] | -0.001 [-0.076, 0.074] (not significant) |
| uhc | 120 | -0.001 [-0.124, 0.121] | 120 | -0.006 [-0.115, 0.103] | -0.005 [-0.169, 0.159] (not significant) |

## How fights ended (acs-fight `end`)

| Kit | paper | inprocess |
|---|---|---|
| axe | death=60 draw=3 win=57 | death=60 draw=2 win=58 |
| ranked:pot | death=1 draw=118 win=1 | draw=117 |
| ranked:smp | death=60 draw=1 win=59 | death=58 draw=2 win=57 |
| sword | death=60 draw=2 win=58 | death=59 draw=2 win=57 |
| uhc | death=60 draw=2 win=58 | death=60 draw=4 win=56 |
