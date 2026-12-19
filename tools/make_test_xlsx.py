# -*- coding: utf-8 -*-
"""造两份结构接近真实导出的 xlsx，用于测试 Xlsx 解析。"""
import os
import sys
from datetime import datetime
from openpyxl import Workbook

OUT = sys.argv[1] if len(sys.argv) > 1 else "."


def wechat_style(path):
    """模仿微信「用于个人对账」导出的表：前面若干行说明，然后才是表头。"""
    wb = Workbook()
    ws = wb.active
    ws.title = "微信支付账单明细"
    ws.append(["微信支付账单明细"])
    ws.append(["微信昵称：[测试用户]"])
    ws.append(["起始时间：[2026-11-01 00:00:00] 终止时间：[2026-11-30 23:59:59]"])
    ws.append([])
    ws.append(["----------------------微信支付账单明细列表--------------------"])
    ws.append(["交易时间", "交易类型", "交易对方", "商品", "收/支", "金额(元)",
               "支付方式", "当前状态", "交易单号", "商户单号", "备注"])
    rows = [
        ["2026-11-03 12:30:15", "商户消费", "星砂咖啡", "生椰拿铁", "支出", 19.9,
         "零钱", "支付成功", "1001", "2001", ""],
        ["2026-11-04 08:05:00", "商户消费", "云帆打车", "快车", "支出", 23.5,
         "零钱", "支付成功", "1002", "2002", ""],
        ["2026-11-05 20:00:00", "转账", "甲某", "转账", "收入", 200.0,
         "零钱", "已收钱", "1003", "2003", ""],
        ["2026-11-06 09:00:00", "商户消费", "某餐厅", "午餐", "支出", 58.0,
         "零钱", "已全额退款", "1004", "2004", ""],
        ["2026-11-07 10:00:00", "商户消费", "星砂便利店", "日用品", "支出", 6.5,
         "零钱", "支付成功", "1005", "2005", ""],
    ]
    for r in rows:
        ws.append(r)
    wb.save(path)
    return path


def serial_dates(path):
    """日期用真正的 Excel 日期单元格（内部是序列号），验证序列号换算。"""
    wb = Workbook()
    ws = wb.active
    ws.title = "账单明细"
    ws.append(["支付宝账单明细"])
    ws.append([])
    ws.append(["交易时间", "交易分类", "交易对方", "商品说明", "收/支", "金额", "交易状态"])
    rows = [
        [datetime(2026, 11, 8, 19, 20, 0), "餐饮美食", "星砂火锅", "火锅", "支出", 366.0, "交易成功"],
        [datetime(2026, 11, 9, 7, 45, 30), "交通出行", "地铁", "地铁票", "支出", 6.0, "交易成功"],
        [datetime(2026, 11, 10, 12, 0, 0), "日用百货", "某商店", "鞋子", "支出", 120.0, "交易成功"],
    ]
    for r in rows:
        c = ws.append(r)
    # 给日期列设成日期格式，逼真一点
    for row in range(4, 4 + len(rows)):
        ws.cell(row=row, column=1).number_format = "yyyy-mm-dd hh:mm:ss"
    wb.save(path)
    return path


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    print(wechat_style(os.path.join(OUT, "wechat_style.xlsx")))
    print(serial_dates(os.path.join(OUT, "serial_dates.xlsx")))
