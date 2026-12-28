# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The tasks given to the assistants, and their answers, computed here without MOLAP.

A task: its id, its language, the signature of the function to write, what it is to do. T, the first twenty, are those the
documentation was improved with; U, the ten others, were written afterwards.
"""
import csv
import os
import statistics as st

SALES_CSV = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../examples/kotlin/src/test/resources/sales.csv"), encoding="utf-8").read()

SALES="`csv` is the text of a CSV file with the columns date (such as 2026-01-05), region, city, product, units (integers) and price (decimals)."
DF="Kotlin", "fun solve(csv: String): DataFrame<*, String, *>"
T=[
("t01",*DF,SALES+" Return, for each region, the total units and the average price, in the columns region, units, average price, the region with the most units first."),
("t02",*DF,SALES+" Return the orders of at least 5 units whose product is not Laptop, with the columns city, product, units, price only, by price ascending, then by units descending."),
("t03",*DF,SALES+" Return every row in its original order with all its columns and two more: revenue (units times price) and city total (the revenue of all the orders of the same city)."),
("t04",*DF,SALES+" Return, for each region, its order with the most units: the columns region, city, units, one row per region."),
("t05",*DF,SALES+" Return a table with a row per region and a column per product (region, Laptop, Phone, Tablet), each cell the total units, null where there is no order."),
("t06","Kotlin","fun solve(csv: String, targets: String): DataFrame<*, String, *>",SALES+" `targets` is the text of a CSV file with the columns city and units, the units planned for some of the cities. Return every order in its original order with the columns city, units, target units: the planned units of its city, null if there is no plan."),
("t07",*DF,SALES+" Return the total units per month, in the columns month (1 to 12, a whole number) and units, by month."),
("t08",*DF,SALES+" Return every row in its original order with the columns city, units, running: the total of the units of that city up to and including this order."),
("t09","Kotlin","fun solve(csv: String): DataFrame<*, String, *>","`csv` is the text of a CSV file of meter readings with the columns sensor, hour and kwh, the hours of each sensor in order; some kwh are empty. Return every row in its original order with the columns sensor, hour, kwh, each empty kwh replaced by the last known one of the same sensor (it stays null if there is none before)."),
("t10",*DF,SALES+" Return, for each product, the columns product, median units, cities (how many different cities ordered it), 90th percentile (of the units, interpolated linearly), in the order the products first appear."),
("t11","Kotlin","fun solve(csv: String): String",SALES+" Sort the orders by units, the most first, orders with the same units staying in the order of the file, and return the city of the third order."),
("t12","Kotlin","fun solve(csv: String): Pair<Number, Number>",SALES+" Load the orders in a table whose cells can be edited. Build the total units per region once. Take the total of East; then set the units of the first order of the table (which is in East) to 13, and take the total of East again from the same result, without building it again. Return both."),
("t13","Kotlin","fun solve(sales: String, cantons: String): DataFrame<*, String, *>","`sales` is the text of a CSV file with the columns date, region, city, product, units, price, and `cantons` one with the columns city, canton. With an SQL query, return the two cantons with the largest revenue (units times price), largest first, in the columns canton, revenue."),
("t14","Kotlin","fun solve(csv: String, file: java.io.File): DataFrame<*, String, *>",SALES+" Write the orders of the region West to `file` in the Parquet format, then read that file and return what was read."),
("t15",*DF,SALES+" Return every row in its original order with the columns region, units, rank: the rank of the order by units within its region, the most units being 1, ties sharing a rank and the next rank following without a gap."),
("t16","Kotlin","fun solve(csv: String): Map<String, Number>",SALES+" With MOLAP's OLAP cube, aggregate the units, drill down to the regions, then to their cities, and return the total units of each city of the region West, by the name of the city."),
("t17","Kotlin","fun solve(csv: String): Map<String, Int>",SALES+" A page has two linked bar charts, one of the regions and one of the products. With MOLAP's crossfilter, select West in the chart of the regions, and return the number of orders of each product that the other chart then shows, by the name of the product."),
("t18","Java","public static DataFrame<?, String, ?> solve(String csv)",SALES+" Return, for each product, the total units and the average price, in the columns product, units, average price, the product with the most units first."),
("t19","Java","public static DataFrame<?, String, ?> solve(String csv)",SALES+" Return the orders of at least 5 units with a price below 600, with the columns city, product, units only, in their original order."),
("t20","Kotlin","fun solve(points: String, zoneWkt: String): List<String>","`points` is the text of a CSV file with the columns name, longitude, latitude, and `zoneWkt` a polygon as well-known text in the same coordinates. With MOLAP's spatial join, return the names of the points within the polygon, in the order of the file."),
]
U=[
("u01","Java","public static DataFrame<?, String, ?> solve(String csv, String cantons)",SALES+" `cantons` is the text of a CSV file with the columns city, canton. Return every order in its original order with the columns city, units, canton, the canton null where `cantons` does not have the city."),
("u02","Java","public static DataFrame<?, String, ?> solve(String csv)",SALES+" Return a table with a row per region and a column per product (region, Laptop, Phone, Tablet), each cell the total units, null where there is no order."),
("u03","Kotlin","fun solve(csv: String): Map<String, Number>",SALES+" With MOLAP's OLAP cube, aggregate the average price, drill down to the products, then to their regions, and return the average price of the product Phone in each region, by the name of the region."),
("u04","Kotlin","fun solve(points: String, zones: Map<String, String>): DataFrame<*, String, *>","`points` is the text of a CSV file with the columns name, longitude, latitude, and `zones` gives polygons by their name, as well-known text in the same coordinates. With MOLAP's spatial join, return the number of points within each zone, in the columns zone, count, the zone with the most points first. Zones without a point are left out."),
("u05","Kotlin","fun solve(csv: String): DataFrame<*, String, *>","`csv` is the text of a CSV file of meter readings with the columns sensor, hour and kwh, the hours of each sensor in order; some kwh are empty. Return every row in its original order with the columns sensor, hour, kwh, each empty kwh replaced by the next known one of the same sensor (it stays null if there is none after)."),
("u06",*DF,SALES+" Return, for each region that has at least two orders, its order with the second most units: the columns region, city, units, the regions in the order they first appear."),
("u07","Kotlin","fun solve(csv: String): DataFrame<*, String, *>","`csv` is the text of a CSV file with the columns city, 2024, 2025, 2026. Return it in long form, in the columns city, year (as text) and visitors, the three years of the first city first, leaving out the rows without a number."),
("u08",*DF,SALES+" Return every row in its original order with the columns city, units, mean: the mean of the units of this order and the order before it of the same city (for the first order of a city, its own units)."),
("u09","Kotlin","fun solve(csv: String): Map<String, Int>",SALES+" With MOLAP's crossfilter, keep the orders of 4 to 8 units (both included) and of the products Phone, and return how many of them each region has, by the name of the region. Regions without any may be given with 0 or left out."),
("u10",*DF,SALES+" With an SQL query, return the total units of each week, in the columns week (its Monday, as text such as 2026-01-05) and units, by week, for the weeks with more than 6 units."),
]

# --- The answers: E the rows by task, C the columns of those that are a table ---
R=list(csv.DictReader(SALES_CSV.splitlines()))
for r in R: r["units"]=int(r["units"]); r["price"]=float(r["price"]); r["rev"]=r["units"]*r["price"]
def uniq(k): return list(dict.fromkeys(r[k] for r in R))
def g(k,v): return [r for r in R if r[k]==v]
S=lambda rs:sum(r["units"] for r in rs)
E={}
E["t01"]=sorted([[a,S(g("region",a)),st.mean(r["price"] for r in g("region",a))] for a in uniq("region")],key=lambda x:-x[1])
E["t02"]=[[r["city"],r["product"],r["units"],r["price"]] for r in sorted([r for r in R if r["units"]>=5 and r["product"]!="Laptop"],key=lambda r:(r["price"],-r["units"]))]
E["t03"]=[[r["date"],r["region"],r["city"],r["product"],r["units"],r["price"],r["rev"],sum(q["rev"] for q in g("city",r["city"]))] for r in R]
E["t04"]=[(lambda m:[a,m["city"],m["units"]])(max(g("region",a),key=lambda r:r["units"])) for a in uniq("region")]
E["t05"]=[[a]+[(lambda x:S(x) if x else None)([r for r in g("region",a) if r["product"]==p]) for p in("Laptop","Phone","Tablet")] for a in uniq("region")]
tg={"Zurich":20,"Geneva":15,"Chur":3}
E["t06"]=[[r["city"],r["units"],tg.get(r["city"])] for r in R]
E["t07"]=[[m,S([r for r in R if int(r["date"][5:7])==m])] for m in(1,2)]
c={};E["t08"]=[]
for r in R: c[r["city"]]=c.get(r["city"],0)+r["units"]; E["t08"].append([r["city"],r["units"],c[r["city"]]])
E["t09"]=[["b",1,None],["a",1,1.5],["a",2,1.5],["b",2,4.0],["a",3,2.5],["b",3,4.0],["b",4,4.0]]
def pc(v,p):
    v=sorted(v);i=(len(v)-1)*p;l=int(i);return v[l]+(v[min(l+1,len(v)-1)]-v[l])*(i-l)
E["t10"]=[[p,st.median(r["units"] for r in g("product",p)),len({r["city"] for r in g("product",p)}),pc([r["units"] for r in g("product",p)],.9)] for p in uniq("product")]
E["t11"]=[[sorted(R,key=lambda r:-r["units"])[2]["city"]]]
E["t12"]=[[S(g("region","East")),S(g("region","East"))+10]]
ca={"Zurich":"ZH","Geneva":"GE","Bern":"BE","Lausanne":"VD","Basel":"BS","Lucerne":"LU"};d={}
for r in R:d[ca[r["city"]]]=d.get(ca[r["city"]],0)+r["rev"]
E["t13"]=[list(x) for x in sorted(d.items(),key=lambda x:-x[1])[:2]]
E["t14"]=[[r[k] for k in("date","region","city","product","units","price")] for r in g("region","West")]
E["t15"]=[[r["region"],r["units"],1+len({q["units"] for q in g("region",r["region"]) if q["units"]>r["units"]})] for r in R]
E["t16"]=sorted([a,S(g("city",a))] for a in {r["city"] for r in g("region","West")})
E["t17"]=sorted([p,len([r for r in g("region","West") if r["product"]==p])] for p in uniq("product"))
E["t18"]=sorted([[p,S(g("product",p)),st.mean(r["price"] for r in g("product",p))] for p in uniq("product")],key=lambda x:-x[1])
E["t19"]=[[r["city"],r["product"],r["units"]] for r in R if r["units"]>=5 and r["price"]<600]
E["t20"]=[["Zurich"],["Basel"]]
C={"t01":"region,units,average price","t02":"city,product,units,price","t03":"date,region,city,product,units,price,revenue,city total","t04":"region,city,units","t05":"region,Laptop,Phone,Tablet","t06":"city,units,target units","t07":"month,units","t08":"city,units,running","t09":"sensor,hour,kwh","t10":"product,median units,cities,90th percentile","t13":"canton,revenue","t14":"date,region,city,product,units,price","t15":"region,units,rank","t18":"product,units,average price","t19":"city,product,units"}
E["u01"]=[[r["city"],r["units"],{"Zurich":"ZH","Geneva":"GE","Basel":"BS"}.get(r["city"])] for r in R]
E["u02"]=E["t05"]
E["u03"]=sorted([a,st.mean(r["price"] for r in g("region",a) if r["product"]=="Phone")] for a in uniq("region"))
E["u04"]=[["north",2],["west",1]]
E["u05"]=[["b",1,4.0],["a",1,1.5],["a",2,2.5],["b",2,4.0],["a",3,2.5],["b",3,None],["b",4,None]]
E["u06"]=[(lambda s:[a,s[1]["city"],s[1]["units"]])(sorted(g("region",a),key=lambda r:-r["units"])) for a in uniq("region")]
E["u07"]=[["Zurich","2024",10],["Zurich","2025",12],["Zurich","2026",9],["Bern","2024",4],["Bern","2026",6]]
l={};E["u08"]=[]
for r in R: p=l.get(r["city"]); E["u08"].append([r["city"],r["units"],r["units"] if p is None else (p+r["units"])/2]); l[r["city"]]=r["units"]
E["u09"]=sorted([a,n] for a in uniq("region") if (n:=len([r for r in g("region",a) if 4<=r["units"]<=8 and r["product"]=="Phone"])))
wk={}
for r in R: wk[r["date"]]=wk.get(r["date"],0)+r["units"]
E["u10"]=[[k,v] for k,v in sorted(wk.items()) if v>6]
C.update({"u01":"city,units,canton","u02":"region,Laptop,Phone,Tablet","u04":"zone,count","u05":"sensor,hour,kwh","u06":"region,city,units","u07":"city,year,visitors","u08":"city,units,mean","u10":"week,units"})
