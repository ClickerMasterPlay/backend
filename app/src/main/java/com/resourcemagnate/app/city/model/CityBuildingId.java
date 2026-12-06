package com.resourcemagnate.app.city.model;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class CityBuildingId implements Serializable {
    private UUID userId;
    private String buildingCode;
}
