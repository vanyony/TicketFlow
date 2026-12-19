package com.ticketflow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.*;
import java.util.*;

record Performance(Long id, String title, String city, String venue) {}

@Mapper
interface CatalogMapper extends BaseMapper<Performance> {
    @Select("SELECT id,performance_id,starts,opens,ends,quota FROM show_session ORDER BY starts")
    List<Map<String,Object>> sessions();

    @Select("SELECT id,sid,name,price FROM tier ORDER BY price")
    List<Map<String,Object>> tiers();

    @Select("SELECT id,available FROM tier WHERE sid=#{sid}")
    List<Map<String,Object>> stocks(long sid);
}
