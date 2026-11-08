package com.ticketcloud.movie.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("cinema")
public class Cinema {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 影院名称 */
    private String name;
    /** 所在城市 */
    private String city;
    /** 详细地址 */
    private String address;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
}
