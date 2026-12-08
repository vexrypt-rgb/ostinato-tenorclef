# crystal-mace fix runs: commands and numbers

Fleet: ./gradlew runHeadlessMulti -PmultiXmx=6g -PmultiArgs="--bots 20 --prefix G --host 127.0.0.1 --port 25566 --control-port 18085 --no-stdin --seconds 10800 --config-root $S/acad/config" -Dostinato.pvp.logdir=$S/acad/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=...
Plan: curl -X POST --data @plan.json http://127.0.0.1:18085/academy/start (Paper 26.3, Easy)
Stats: python3 fightstats.py <fights dir> <since epoch s> <until epoch s> (per-kit decision ticks and damage from every fighter's log)

## crystal-mace-fix-1 (before the push-out, dig and wall fixes)
```
crystal: logs=24 res={'lost': 24} dealt/log=190.2 taken/log=190.5 pops=0 ticks=144036
   dec: crystal 51.9%, strafe 19.0%, hit 10.3%, eat 7.5%, jump 2.4%, jump+foot 2.4%, chase 1.9%, crystal+foot 1.7%, crystal+foot- 1.1%, swap 0.9%, dig 0.5%, strafe+foot 0.3%, hit+foot 0.1%, eat+foot 0.0%
mace: logs=12 res={'lost': 12} dealt/log=103.9 taken/log=103.2 pops=0 ticks=72114
   dec: mace 29.2%, dig 18.6%, strafe 17.9%, swap 11.9%, block 8.7%, eat 6.6%, pearl 1.5%, chase 1.0%, wind 0.8%, flick 0.7%, hit 0.6%, jump 0.5%, dodge-off 0.5%, pot 0.4%
```

## crystal-mace-fix-2
```
crystal: logs=24 res={'lost': 24} dealt/log=195.3 taken/log=195.7 pops=0 ticks=144065
   dec: crystal 53.2%, strafe 17.9%, eat 7.9%, chase 7.6%, hit 6.0%, jump 2.4%, crystal+foot- 2.0%, crystal+foot 1.1%, swap 0.9%, dig 0.4%, strafe+foot 0.3%, jump+foot 0.2%, hit+foot 0.1%, strafe+foot- 0.0%
mace: logs=12 res={'lost': 8, 'win': 2, 'death': 2} dealt/log=124.6 taken/log=124.8 pops=0 ticks=67455
   dec: mace 33.4%, strafe 24.1%, swap 13.4%, block 11.3%, eat 8.5%, chase 1.9%, pearl 1.6%, wind 1.3%, hit 0.8%, flick 0.8%, jump 0.5%, dodge-off 0.5%, pot 0.5%, drop 0.4%
```

logs/: crystal-mace-fix-1 G8-2-G9 (G9 pearls into the barrier wall at tick 536, walks out the far side by 608, G8 decides dig from 797 to the timeout) and G4-1-G5 (the foe's mace/axe swap every tick at 99-100 and 665-668: `@item` lines are the foe's held item; this is the diver's breach-slam loop, fixed after train-1v1-1 round 1).
