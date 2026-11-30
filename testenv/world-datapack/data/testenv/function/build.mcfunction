# Run once by testenv/make-world.sh, with the chunks force-loaded. The built scenes float at y = 100 north of spawn,
# 60 blocks apart, each seen from its north side looking south. Their origins are also in WorldLayout.java.

# water_and_glass: an aquarium of light blue glass filled with water around a red glass column, behind a row of other
# translucent blocks, so that several layers of translucent geometry are in front of each other.
execute positioned -40 100 -220 run fill ~ ~ ~ ~10 ~ ~10 smooth_stone
execute positioned -40 100 -220 run fill ~1 ~1 ~3 ~9 ~5 ~10 light_blue_stained_glass hollow
execute positioned -40 100 -220 run fill ~2 ~5 ~4 ~8 ~5 ~9 air
execute positioned -40 100 -220 run fill ~2 ~1 ~4 ~8 ~4 ~9 water
execute positioned -40 100 -220 run fill ~5 ~1 ~6 ~5 ~4 ~7 red_stained_glass
execute positioned -40 100 -220 run fill ~2 ~1 ~1 ~2 ~2 ~1 yellow_stained_glass
execute positioned -40 100 -220 run fill ~4 ~1 ~1 ~4 ~3 ~1 green_stained_glass
execute positioned -40 100 -220 run fill ~6 ~1 ~1 ~6 ~2 ~1 ice
execute positioned -40 100 -220 run fill ~8 ~1 ~1 ~8 ~3 ~1 magenta_stained_glass_pane
execute positioned -40 100 -220 run setblock ~9 ~1 ~1 slime_block
execute positioned -40 100 -220 run setblock ~1 ~1 ~1 honey_block

# block_entities: chests, signs, banners, a bed, a skull, a shulker box and a pot, facing the camera.
execute positioned -100 100 -220 run fill ~ ~ ~ ~10 ~ ~10 smooth_stone
execute positioned -100 100 -220 run fill ~ ~1 ~6 ~10 ~4 ~6 stone_bricks
execute positioned -100 100 -220 run setblock ~1 ~1 ~3 chest[facing=north]
execute positioned -100 100 -220 run setblock ~3 ~1 ~3 chest[facing=north,type=right]
execute positioned -100 100 -220 run setblock ~4 ~1 ~3 chest[facing=north,type=left]
execute positioned -100 100 -220 run setblock ~6 ~1 ~3 ender_chest[facing=north]
execute positioned -100 100 -220 run setblock ~8 ~1 ~3 purple_shulker_box
execute positioned -100 100 -220 run setblock ~1 ~1 ~1 oak_sign[rotation=8]{front_text:{messages:["Sodium","testenv","",""]}}
execute positioned -100 100 -220 run setblock ~3 ~1 ~1 white_banner[rotation=8]{patterns:[{color:"red",pattern:"minecraft:cross"},{color:"blue",pattern:"minecraft:border"}]}
execute positioned -100 100 -220 run setblock ~6 ~1 ~1 red_bed[part=foot,facing=south]
execute positioned -100 100 -220 run setblock ~6 ~1 ~2 red_bed[part=head,facing=south]
execute positioned -100 100 -220 run setblock ~8 ~1 ~1 skeleton_skull[rotation=8]
execute positioned -100 100 -220 run setblock ~9 ~1 ~1 decorated_pot
execute positioned -100 100 -220 run setblock ~2 ~2 ~5 spruce_wall_sign[facing=north]{front_text:{messages:["","Wall sign","",""]}}
execute positioned -100 100 -220 run setblock ~5 ~4 ~5 blue_wall_banner[facing=north]
execute positioned -100 100 -220 run setblock ~8 ~3 ~5 oak_wall_hanging_sign[facing=north]

# fluids: a walled stone basin split in two, water poured from a pillar on the left, lava from a pillar on the right.
execute positioned -160 100 -220 run fill ~ ~ ~ ~14 ~1 ~14 stone
execute positioned -160 100 -220 run fill ~1 ~1 ~1 ~13 ~1 ~13 air
execute positioned -160 100 -220 run fill ~7 ~1 ~ ~7 ~1 ~14 stone
execute positioned -160 100 -220 run fill ~3 ~1 ~10 ~3 ~3 ~10 stone
execute positioned -160 100 -220 run setblock ~3 ~4 ~10 water
execute positioned -160 100 -220 run fill ~11 ~1 ~10 ~11 ~2 ~10 stone
execute positioned -160 100 -220 run setblock ~11 ~3 ~10 lava

say BUILD OK
