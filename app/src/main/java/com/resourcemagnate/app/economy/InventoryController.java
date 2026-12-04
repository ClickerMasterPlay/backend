package com.resourcemagnate.app.economy;

import com.resourcemagnate.app.auth.CurrentUser;

import com.resourcemagnate.app.economy.dto.InventoryResponse;
import com.resourcemagnate.app.economy.dto.MachineCollectionResponse;
import com.resourcemagnate.app.economy.dto.MachineStateResponse;
import com.resourcemagnate.app.economy.dto.ToolEquipmentResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/inventory")
@RequiredArgsConstructor
public class InventoryController {

    private final InventoryService inventoryService;
    private final MachineCollectionService machineCollectionService;

    @GetMapping
    public ResponseEntity<InventoryResponse> inventory(
            @CurrentUser UUID userId
    ) {
        return ResponseEntity.ok(inventoryService.getInventory(userId));
    }

    @PostMapping("/tools/{toolCode}/equip")
    public ResponseEntity<ToolEquipmentResponse> equipTool(
            @CurrentUser UUID userId,
            @PathVariable String toolCode
    ) {
        return ResponseEntity.ok(inventoryService.equipTool(userId, toolCode));
    }

    @DeleteMapping("/tools/equipped")
    public ResponseEntity<ToolEquipmentResponse> unequipTool(
            @CurrentUser UUID userId
    ) {
        return ResponseEntity.ok(inventoryService.unequipTool(userId));
    }

    @PostMapping("/machines/collect")
    public ResponseEntity<MachineCollectionResponse> collectMachines(
            @CurrentUser UUID userId
    ) {
        return ResponseEntity.ok(machineCollectionService.collect(userId));
    }

    @PostMapping("/machines/{machineCode}/install")
    public ResponseEntity<MachineStateResponse> installMachine(
            @CurrentUser UUID userId,
            @PathVariable String machineCode
    ) {
        return ResponseEntity.ok(
                machineCollectionService.install(userId, machineCode)
        );
    }

    @PostMapping("/machines/{machineCode}/uninstall")
    public ResponseEntity<MachineStateResponse> uninstallMachine(
            @CurrentUser UUID userId,
            @PathVariable String machineCode
    ) {
        return ResponseEntity.ok(
                machineCollectionService.uninstall(userId, machineCode)
        );
    }
}
