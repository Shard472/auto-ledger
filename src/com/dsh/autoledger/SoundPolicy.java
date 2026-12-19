package com.dsh.autoledger;

final class SoundPolicy {
    static String blocked(boolean enabled,int percent,boolean dnd,boolean follow,boolean normal,int media){
        if(!enabled) return "这类音效已关闭";
        if(percent<=0) return "小账音效音量为零";
        if(dnd) return "系统勿扰已开启或状态不可用";
        if(follow && !normal) return "已跟随手机静音或振动";
        if(media<=0) return "媒体音量为零，请调高媒体音量";
        return null;
    }
}
