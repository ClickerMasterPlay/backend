package com.resourcemagnate.app.city;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum CityBuildingCode {
    GRAY_HOUSE("gray_house"),
    BLUE_HOUSE("blue_house"),
    TAVERN("tavern"),
    FORGE("forge"),
    CHAPEL("chapel"),
    MILL("mill"),
    CASTLE("castle");

    private final String code;

    CityBuildingCode(String code) {
        this.code = code;
    }

    @JsonValue
    public String code() {
        return code;
    }

    @JsonCreator
    public static CityBuildingCode fromCode(String code) {
        for (CityBuildingCode value : values()) {
            if (value.code.equals(code)) return value;
        }
        throw new IllegalArgumentException("Unknown city building: " + code);
    }
}
