package com.easy.cd.dto;

import lombok.Data;

@Data
public class ServiceGroupCreateDTO {

    private Long environmentId;

    private String name;

    private String navIcon;
}
