# Fast lane A/B: paper vs inprocess

95% intervals in brackets. Differences are inprocess minus paper; rate ratios are inprocess over paper.

## Fights per hour (wall clock)

`matches / s` is matches over wall seconds; `game s` is the academy's own cell time, which follows the server clock (game time on a lockstep server).

| Kit | paper matches / s | paper game s | paper /h | inprocess matches / s | inprocess game s | inprocess /h | ratio |
|---|---|---|---|---|---|---|---|
| axe | 60 / 103 | 102 | 2099 [1630, 2704] | 60 / 12 | 93 | 17851 [13860, 22991] | 8.50 [5.95, 12.16] |
| ranked:pot | 60 / 1826 | 1826 | 118 [92, 152] | 60 / 170 | 1823 | 1267 [984, 1632] | 10.71 [7.49, 15.32] |
| ranked:smp | 60 / 690 | 690 | 313 [243, 403] | 60 / 78 | 851 | 2766 [2147, 3562] | 8.83 [6.17, 12.63] |
| sword | 60 / 87 | 85 | 2494 [1937, 3212] | 60 / 16 | 78 | 13416 [10417, 17279] | 5.38 [3.76, 7.69] |
| uhc | 60 / 282 | 282 | 765 [594, 986] | 60 / 64 | 907 | 3364 [2612, 4333] | 4.40 [3.07, 6.29] |
| **all** | 300 / 2987 | | 362 [323, 405] | 300 / 341 | | 3167 [2828, 3547] | 8.76 [7.46, 10.28] |

## Outcomes

| Kit | paper decided | inprocess decided | difference | paper timeouts | inprocess timeouts |
|---|---|---|---|---|---|
| axe | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |
| ranked:pot | 1/60 0.02 [0.00, 0.09] | 0/60 0.00 [0.00, 0.06] | -0.02 [-0.09, 0.05] (not significant) | 59 | 60 |
| ranked:smp | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |
| sword | 60/60 1.00 [0.94, 1.00] | 60/60 1.00 [0.94, 1.00] | 0.00 [-0.06, 0.06] (not significant) | 0 | 0 |
| uhc | 60/60 1.00 [0.94, 1.00] | 37/60 0.62 [0.49, 0.73] | -0.38 [-0.51, -0.26] | 0 | 23 |

## Fight value (CombatOutcome acs-fight, one record per bot per fight)

`margin` is |score| (how one-sided a fight was, in health bars), `dealt` the foe health taken (`foes`), `ticks` the fight length, `least` the lowest own health. `score` itself sums to zero over the two sides.

| Kit | n paper | paper margin | n inprocess | inprocess margin | difference |
|---|---|---|---|---|---|
| axe | 120 | 0.254 [0.225, 0.283] | 120 | 0.329 [0.293, 0.364] | 0.075 [0.028, 0.121] |
| ranked:pot | 120 | 0.121 [0.105, 0.137] | 120 | 0.141 [0.120, 0.162] | 0.020 [-0.007, 0.046] (not significant) |
| ranked:smp | 120 | 0.146 [0.129, 0.164] | 120 | 0.173 [0.151, 0.195] | 0.027 [-0.002, 0.055] (not significant) |
| sword | 120 | 0.244 [0.227, 0.261] | 120 | 0.234 [0.231, 0.236] | -0.011 [-0.028, 0.007] (not significant) |
| uhc | 120 | 0.607 [0.551, 0.663] | 120 | 0.303 [0.246, 0.360] | -0.304 [-0.384, -0.223] |

| Kit | n paper | paper dealt | n inprocess | inprocess dealt | difference |
|---|---|---|---|---|---|
| axe | 120 | 0.867 [0.836, 0.898] | 120 | 0.836 [0.797, 0.875] | -0.031 [-0.081, 0.018] (not significant) |
| ranked:pot | 120 | 0.377 [0.351, 0.403] | 120 | 0.354 [0.330, 0.379] | -0.023 [-0.059, 0.013] (not significant) |
| ranked:smp | 120 | 0.922 [0.904, 0.940] | 120 | 0.910 [0.888, 0.933] | -0.011 [-0.040, 0.017] (not significant) |
| sword | 120 | 0.875 [0.850, 0.899] | 120 | 0.886 [0.865, 0.907] | 0.011 [-0.021, 0.044] (not significant) |
| uhc | 120 | 0.694 [0.627, 0.761] | 120 | 0.437 [0.352, 0.522] | -0.257 [-0.366, -0.148] |

| Kit | n paper | paper ticks | n inprocess | inprocess ticks | difference |
|---|---|---|---|---|---|
| axe | 120 | 76.2 [73.4, 79.1] | 120 | 71.2 [68.9, 73.5] | -5.1 [-8.7, -1.4] |
| ranked:pot | 120 | 2397.8 [2395.1, 2400.6] | 120 | 2399.0 [2399.0, 2399.0] | 1.2 [-1.6, 3.9] (not significant) |
| ranked:smp | 120 | 836.9 [781.4, 892.4] | 120 | 1022.1 [922.5, 1121.7] | 185.2 [71.2, 299.2] |
| sword | 120 | 54.0 [52.1, 56.0] | 120 | 49.8 [49.6, 50.0] | -4.2 [-6.2, -2.3] |
| uhc | 120 | 305.8 [280.7, 330.9] | 120 | 1117.4 [934.9, 1300.0] | 811.7 [627.4, 995.9] |

| Kit | n paper | paper least | n inprocess | inprocess least | difference |
|---|---|---|---|---|---|
| axe | 120 | 0.162 [0.138, 0.185] | 120 | 0.193 [0.164, 0.222] | 0.031 [-0.006, 0.069] (not significant) |
| ranked:pot | 120 | 0.372 [0.365, 0.378] | 120 | 0.381 [0.378, 0.383] | 0.009 [0.002, 0.016] |
| ranked:smp | 120 | 0.025 [0.021, 0.030] | 120 | 0.026 [0.022, 0.030] | 0.001 [-0.005, 0.007] (not significant) |
| sword | 120 | 0.162 [0.150, 0.174] | 120 | 0.143 [0.141, 0.146] | -0.019 [-0.031, -0.007] |
| uhc | 120 | 0.263 [0.220, 0.306] | 120 | 0.374 [0.324, 0.425] | 0.111 [0.045, 0.178] |

| Kit | n paper | paper score | n inprocess | inprocess score | difference |
|---|---|---|---|---|---|
| axe | 120 | -0.003 [-0.057, 0.051] | 120 | 0.000 [-0.069, 0.070] | 0.003 [-0.084, 0.091] (not significant) |
| ranked:pot | 120 | 0.007 [-0.020, 0.034] | 120 | 0.000 [-0.033, 0.033] | -0.007 [-0.049, 0.036] (not significant) |
| ranked:smp | 120 | 0.000 [-0.031, 0.032] | 120 | 0.000 [-0.038, 0.038] | -0.000 [-0.050, 0.049] (not significant) |
| sword | 120 | 0.001 [-0.047, 0.048] | 120 | 0.005 [-0.037, 0.047] | 0.005 [-0.058, 0.068] (not significant) |
| uhc | 120 | -0.001 [-0.124, 0.121] | 120 | 0.001 [-0.079, 0.080] | 0.002 [-0.144, 0.148] (not significant) |

## How fights ended (acs-fight `end`)

| Kit | paper | inprocess |
|---|---|---|
| axe | death=60 draw=3 win=57 | death=60 win=60 |
| ranked:pot | death=1 draw=118 win=1 | draw=120 |
| ranked:smp | death=60 draw=1 win=59 | death=60 draw=1 win=59 |
| sword | death=60 draw=2 win=58 | death=60 win=60 |
| uhc | death=60 draw=2 win=58 | death=37 draw=46 win=37 |
