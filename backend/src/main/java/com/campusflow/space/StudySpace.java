package com.campusflow.space;

import com.baomidou.mybatisplus.annotation.*;

@TableName("study_space")
public class StudySpace {
    @TableId(type = IdType.AUTO) public Long id;
    public Long version;
    public String name;
    public String dataOrigin;
    public String type;
    public String address;
    public Double latitude;
    public Double longitude;
    public String coordinateSystem;
    public Integer capacity;
    public String openTime;
    public String closeTime;
    public String openDays;
    public Boolean allDay;
    public String facilities;
    public String description;
    public Boolean enabled;
}
