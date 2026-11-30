# Run once by testenv/make-world.sh. Nothing in the world may change while tests run: no time or weather changes,
# no mobs, no random ticks (grass spread, crops, fire, leaf decay), no fire spread.
gamerule advance_time false
gamerule advance_weather false
gamerule spawn_mobs false
gamerule spawn_patrols false
gamerule spawn_wandering_traders false
gamerule random_tick_speed 0
gamerule fire_spread_radius_around_player 0
gamerule mob_drops false
gamerule respawn_radius 0
time set 6000
weather clear
