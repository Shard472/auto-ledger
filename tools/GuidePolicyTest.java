package com.dsh.autoledger;
public class GuidePolicyTest {
    static int checks;
    static void check(boolean v){if(!v)throw new AssertionError(checks); checks++;}
    public static void main(String[] args){
        for(int n=0;n<8;n++)check(GuidePolicy.offer((n&1)>0,(n&2)>0,(n&4)>0)==(n==0));
        for(String brand:new String[]{"iQOO","VIVO","Xiaomi","REDMI","POCO","oppo","OnePlus","realme","HUAWEI","Honor","Samsung","Google","Pixel"}){
            GuidePolicy.Tips t=GuidePolicy.tips(brand,"");
            check(!t.name.equals("通用") && t.text.length()>20);
            check(GuidePolicy.tips("",brand).name.equals(t.name));
        }
        check(GuidePolicy.tips(null,null).name.equals("通用"));
        check(GuidePolicy.tips("iQOO","vivo").text.contains("允许后台高耗电"));
        check(GuidePolicy.tips("honor","huawei").name.equals("荣耀"));
        System.out.println("PASS="+checks+" FAIL=0");
    }
}
