package io.wesner.robert.cb1060.clamplace.listener

import io.wesner.robert.cb1060.clamplace.BlockGroup
import io.wesner.robert.cb1060.clamplace.asRevertible
import io.wesner.robert.cb1060.clamplace.contextOrNull
import io.wesner.robert.cb1060.clamplace.isOccupied
import io.wesner.robert.cb1060.clamplace.isPlacementSuccessful
import io.wesner.robert.cb1060.clamplace.faceLookingAtBlock
import io.wesner.robert.cb1060.clamplace.faceLookingAtBlockHorizontal
import io.wesner.robert.cb1060.clamplace.horizontalFaces
import io.wesner.robert.cb1060.clamplace.isBucketEmptySuccessful
import io.wesner.robert.cb1060.clamplace.isBucketFillSuccessful
import io.wesner.robert.cb1060.clamplace.isPaintingSuccessful
import io.wesner.robert.cb1060.clamplace.takeItem
import net.minecraft.server.EntityPainting
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.craftbukkit.CraftServer
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.craftbukkit.entity.CraftPainting
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.material.Directional
import org.bukkit.material.Door
import org.bukkit.material.MaterialData
import org.bukkit.material.Rails
import org.bukkit.material.TrapDoor

// this honestly took a lot of manual testing, but I am confident in my solutions

class InteractablePlaceListener : Listener {
    @EventHandler(priority = Event.Priority.High, ignoreCancelled = true)
    fun onPlayerInteract(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val (player, clicked, direction, target, item, below) = event.contextOrNull()
            ?: return
        val original = Pair(target.type, target.data)

        val isPlateOnFence = item.type in setOf(Material.STONE_PLATE, Material.WOOD_PLATE) && below.type == Material.FENCE
        val isTrapdoorOnSpecial = item.type == Material.TRAP_DOOR && (
            clicked.type in BlockGroup.trapdoorAllowAttachTo // also includes top-side clicks
            || (direction == BlockFace.UP && clicked.type in BlockGroup.solid)
        )

        // switch handling to other listener
        if (
            item.type === Material.STEP
            && below.type === Material.STEP
            && item.data.data == below.data
        ) {
            return
        }

        // return early without cancelling event so the other one can take over!
        if (target.isOccupied && item.type in BlockGroup.stair) return

        // always cancel on sneak click on interactible to be close to modern and not have random interactions
        if (clicked.type in BlockGroup.interactable && player.isSneaking) event.isCancelled = true

        if (item.type in BlockGroup.alwaysAllowed) {
            // if player is not sneaking but clicked is interactable, do the interaction
            if (!player.isSneaking && clicked.type in BlockGroup.interactable && clicked.type !in BlockGroup.pseudoInteractable) return
        } else if (
            isPlateOnFence
            || isTrapdoorOnSpecial
        ) {
            // pass
        } else if (direction == BlockFace.DOWN) {
            // placing things below should always be handled by clamplace, now matter if interactable, to stay modern
            // this allows levers and similar

            // wowzers! this took a while to notice, and I was the one to notice... you should still need to sneak on interactables
            if (!player.isSneaking && clicked.type in BlockGroup.interactable && clicked.type !in BlockGroup.pseudoInteractable) return
        } else {
            // only require sneak and stuff on those that are not always allowed or pseudo-interactables
            if (!player.isSneaking && clicked.type !in BlockGroup.pseudoInteractable) return
            // if its not interactable, this handler is not necessary
            if (clicked.type !in BlockGroup.interactable) return
            // no trap door stacking in beta!! >:(
            if (item.type == Material.TRAP_DOOR && clicked.type == Material.TRAP_DOOR) return
        }

        if (item.type === Material.AIR) return
        if (target.type !in BlockGroup.replaceable) return

        // make sure directions are safe
        if (!materialAllowed(item.type, direction)) return

        // torches and ladders can ignore occupation
        if (target.isOccupied && targetType(item) !in BlockGroup.bypassOccupied) return

        // buttons and co require a solid block
        if (
            item.type in BlockGroup.requireSolidToAttachTo
            && direction != BlockFace.DOWN
            && clicked.type !in BlockGroup.solid
            && !isPlateOnFence
            && !isTrapdoorOnSpecial
        ) {
            return
        }

        // ensure proper chest state
        when (item.type) {
            Material.CHEST -> {
                val getRelativeChests = { block: Block ->
                    horizontalFaces.map { block.getRelative(it) }.filter{ it.type == Material.CHEST }
                }

                // I love Kotlin <3
                val relatives = getRelativeChests(target)

                if (relatives.count() >= 2 || relatives.any { getRelativeChests(it).count() > 0 }) return
            }
            else -> {}
        }

        if (
            item.type in BlockGroup.requireBottomSupport
            && below.type !in BlockGroup.solid
            && !isPlateOnFence
        ) {
            return
        }

        if (
            item.type in BlockGroup.requireBottomSupportOrAttachTo
            && direction == BlockFace.DOWN
            && below.type !in BlockGroup.solid
        ) {
            return
        }

        if (
            item.type in BlockGroup.requireBottomDirt
            && below.type !in setOf(
                Material.DIRT,
                Material.GRASS,
            )
        ) {
            return
        }

        if (
            item.type == Material.DEAD_BUSH
            && below.type !in setOf(
                Material.SAND,
            )
        ) {
            return
        }

        if (
            item.type == Material.CACTUS
            && (
                below.type !in setOf(
                    Material.SAND,
                    Material.CACTUS,
                )
                || horizontalFaces.any { target.getRelative(it).type !in BlockGroup.replaceable }
            )
        ) {
            return
        }

        if (
            item.type in BlockGroup.doorItem
            && target.getRelative(BlockFace.UP).type !in BlockGroup.replaceable
        ) {
            return
        }

        if (!attemptPlace(event)) {
            event.isCancelled = true

            return
        }

        when (item.type) {
            // setting bucket amounts to 1 mirrors vanilla behavior, see issue #3
            Material.WATER_BUCKET, Material.LAVA_BUCKET -> {
                player.itemInHand.type = Material.BUCKET
                player.itemInHand.amount = 1
            }
            Material.BUCKET -> when (original.first) {
                Material.WATER, Material.STATIONARY_WATER -> {
                    player.itemInHand.type = Material.WATER_BUCKET
                    player.itemInHand.amount = 1
                }
                Material.LAVA, Material.STATIONARY_LAVA -> {
                    player.itemInHand.type = Material.LAVA_BUCKET
                    player.itemInHand.amount = 1
                }
                else -> {}
            }
            else -> player.takeItem(item.clone().apply { amount = 1 })
        }

        event.isCancelled = true
    }

    private fun materialAllowed(material: Material, face: BlockFace): Boolean = when {
        // safety filter
        material == Material.AIR -> false

        // paintings are now supported
        material == Material.PAINTING && face in horizontalFaces -> true

        // simply delicious
        material in setOf(Material.CAKE, Material.CAKE_BLOCK) -> true

        // water and lava, we want!
        material in setOf(Material.WATER_BUCKET, Material.LAVA_BUCKET, Material.BUCKET) -> true

        // some items are alright
        material in setOf(
            Material.WOOD_DOOR,
            Material.IRON_DOOR,
            Material.REDSTONE,
            Material.DIODE,
        ) -> true

        // all others non-blocks get rejected, even: cane, bed (complain enough and I might add)
        // signs are janky, and we don't want them!
        material.id > Material.TRAP_DOOR.id -> false

        // cactus only from below a ceiling
        material == Material.CACTUS && face != BlockFace.DOWN -> false

        // conditionally allowed
        material in setOf(
            Material.STONE_BUTTON,
            Material.LADDER,
        ) && face !in horizontalFaces -> false

        // trapdoor has a special fix that allows it to be attached to a block below it
        material == Material.TRAP_DOOR && face == BlockFace.DOWN -> false

        // blocks -> yes!
        else -> true
    }

    private fun attemptPlace(event: PlayerInteractEvent): Boolean {
        val (player, clicked, direction, target, item) = event.contextOrNull()!!
        val oldState = target.state

        // guard against out of bounds blocks
        if (target.y >= target.world.maxHeight - 1) return false

        // change the block
        var (place, check, revert) = when (item.type) {
            Material.PAINTING -> {
                val handle = (clicked.world as CraftWorld).handle

                val entity = EntityPainting(handle, clicked.x, clicked.y, clicked.z, when (direction.oppositeFace) {
                    BlockFace.NORTH -> 3
                    BlockFace.EAST -> 2
                    BlockFace.SOUTH -> 1
                    BlockFace.WEST -> 0
                    else -> -1
                })

                Triple({
                    handle.addEntity(entity)
                }, {
                    isPaintingSuccessful(
                        CraftPainting(Bukkit.getServer() as CraftServer, entity),
                        player,
                        clicked,
                        direction.oppositeFace,
                    )
                }, {
                    handle.removeEntity(entity)
                })
            }
            in BlockGroup.doorItem -> {
                val targets = listOf(target, target.getRelative(BlockFace.UP))
                val reverts = targets.map { it.asRevertible() }

                Triple({
                    targets[0].setTypeIdAndData(targetType(item).id, 0.toByte(), true)
                    targets[1].setTypeIdAndData(targetType(item).id, 8.toByte(), true)
                 }, {
                    isPlacementSuccessful(
                        target,
                        oldState,
                        clicked,
                        item,
                        player,
                    )
                }, {
                    reverts.forEach { it() }
                })
            }
            Material.BUCKET -> {
                val doRevert = target.asRevertible()

                Triple({
                    target.setTypeIdAndData(targetType(item).id, item.data?.data ?: 0.toByte(), true)
                 }, {
                    isBucketFillSuccessful(
                        player,
                        target,
                        BlockFace.SELF,
                        Material.BUCKET,
                        item,
                    )
                }, {
                    doRevert()
                })
            }
            in setOf(Material.WATER_BUCKET, Material.LAVA_BUCKET) -> {
                val doRevert = target.asRevertible()

                Triple({
                    target.setTypeIdAndData(targetType(item).id, item.data?.data ?: 0.toByte(), true)
                }, {
                    isBucketEmptySuccessful(
                        player,
                        target,
                        BlockFace.SELF,
                        item.type,
                        item,
                    )
                }, {
                    doRevert()
                })
            }
            else -> {
                val doRevert = target.asRevertible()

                Triple({
                    target.setTypeIdAndData(targetType(item).id, item.data?.data ?: 0.toByte(), true)
                }, {
                    isPlacementSuccessful(
                        target,
                        oldState,
                        clicked,
                        item,
                        player,
                    )
                }, {
                    doRevert()
                })
            }
        }

        // trust the process (see BlockGroup.torch for details)
        // this is so utterly deranged, yet the single most elegant solution, fucking hell
        if (item.type in BlockGroup.torch && target.y >= 1) {
            val p = place
            val r = revert
            val below = target.getRelative(BlockFace.DOWN)
            val revertBelow = below.asRevertible()

            if (below.type !in BlockGroup.solid || below.type in BlockGroup.pseudoInteractable) {
                place = {
                    // yep, if there is no block below, we 0-tick fake one and make it vanish before the client even knows
                    below.setTypeIdAndData(Material.STONE.id, 0.toByte(), false)
                    p()
                    revertBelow()
                    true
                }
                revert = {
                    revertBelow()
                    r()
                }
            }
        }

        var alreadyChecked = false
        // fun fact: playerbucket events need to fire before the block is changed, which makes sense, but all the janky block events always need to fire after
        if (item.type in setOf(Material.BUCKET, Material.WATER_BUCKET, Material.LAVA_BUCKET)) {
            if (!check()) {
                return false // no revert needed
            }

            alreadyChecked = true
        }

        place()

        // flip and twist
        // fyi: does not need any cloning because getState() is a factory
        val state = target.state
        val updateState = { stateData: MaterialData ->
            state.data = stateData
            state.update(true)
            target.setData(stateData.data, true)
        }
        when (val stateData = target.state.data) {
            is Door -> {
                val above = target.getRelative(BlockFace.UP)
                val aboveStateData = above.state.data as Door
                val face = player.faceLookingAtBlockHorizontal(target).oppositeFace

                listOf(stateData, aboveStateData).forEach { it.setFacingDirection(face) }
                aboveStateData.isTopHalf = true

                target.state.data = stateData
                target.state.update(true)
                target.setData(stateData.data, true)

                above.state.data = aboveStateData
                above.state.update(true)
                above.setData(aboveStateData.data, true)
            }
            is Rails -> {
                stateData.setDirection(
                    player.faceLookingAtBlockHorizontal(target).let {
                        when (target.type) {
                            Material.PUMPKIN, Material.JACK_O_LANTERN -> it
                            else -> it.oppositeFace
                        }
                    },
                    false,
                )
                updateState(stateData)
            }
            is Directional -> {
                when (target.type) {
                    Material.LEVER -> {
                        if (direction.modY != 0) {
                            // taken straight out the Lever.java, very ugly, but its necessary
                            when (player.faceLookingAtBlockHorizontal(target)) {
                                BlockFace.WEST, BlockFace.EAST -> stateData.data =
                                    (stateData.data.toInt() or 5).toByte()

                                BlockFace.SOUTH, BlockFace.NORTH -> stateData.data =
                                    (stateData.data.toInt() or 6).toByte()

                                else -> stateData.data = 2.toByte()
                            }
                        } else {
                            stateData.setFacingDirection(direction)
                        }
                    }

                    Material.PISTON_BASE, Material.PISTON_STICKY_BASE -> {
                        stateData.setFacingDirection(
                            player.faceLookingAtBlock(target).oppositeFace
                        )
                    }

                    in BlockGroup.playerAngledBlocks -> {
                        stateData.setFacingDirection(
                            player.faceLookingAtBlockHorizontal(target).let {
                                when (target.type) {
                                    Material.PUMPKIN, Material.JACK_O_LANTERN, Material.DIODE_BLOCK_OFF, Material.DIODE_BLOCK_ON -> it
                                    else -> it.oppositeFace
                                }
                            }
                        )
                    }

                    Material.TRAP_DOOR -> {
                        stateData.setFacingDirection(
                            when (direction) {
                                BlockFace.UP -> player.faceLookingAtBlock(target).oppositeFace
                                else -> direction
                            }
                        )
                    }

                    else -> {
                        stateData.setFacingDirection(
                            when (target.type) {
                                Material.LADDER -> direction.oppositeFace
                                else -> direction
                            }
                        )
                    }
                }

                updateState(stateData)
            }
        }

        if (!alreadyChecked && !check()) {
            return false.also { revert() }
        }

        if (target.type in setOf(Material.WATER, Material.STATIONARY_WATER) && target.world.environment == World.Environment.NETHER) {
            // retroactively turn into a no-op, should be more stable than preventing the placement,
            // as the permission checks still need to pass
            revert()
        }

        return true
    }

    private fun targetType(item: ItemStack): Material = when (item.type) {
        Material.WATER_BUCKET -> Material.WATER
        Material.LAVA_BUCKET -> Material.LAVA
        Material.BUCKET -> Material.AIR
        Material.CAKE -> Material.CAKE_BLOCK
        Material.REDSTONE -> Material.REDSTONE_WIRE
        Material.DIODE -> Material.DIODE_BLOCK_OFF
        Material.WOOD_DOOR -> Material.WOODEN_DOOR
        Material.IRON_DOOR -> Material.IRON_DOOR_BLOCK
        else -> item.type
    }
}
