"""Deterministic, insert-only performance dataset for the private operations lab."""
import hashlib
import json
from prepare import check_instance, sql
from verify import expect

DATE = "2026-12-16"
DASH = "/mes/dashboard/production?date=" + DATE
BOARD = "/mes/pro/kitting/board?onlyShortage=true"
EXPECTED = {984000 + i for i in (4, 5, 7, 9, 11, 13, 15, 17, 19, 21, 23)}
TABLES = ("mes_pro_work_order", "mes_pro_work_order_bom", "mes_md_item", "mes_wm_material_stock",
          "mes_pro_material_reservation", "mes_wm_transaction")


def dataset():
    """Return a fingerprint of the business inputs only. No data leaves the machine."""
    check_instance()
    lines = []
    for table in TABLES + ("mes_wm_warehouse", "mes_wm_warehouse_location", "mes_wm_warehouse_area",
                           "mes_pro_task", "mes_pro_feedback", "mes_pro_andon_record", "mes_dv_machinery",
                           "mes_qc_ipqc", "mes_md_workstation", "mes_md_workshop"):
        lines.append(sql(f"SELECT * FROM {table} ORDER BY id"))
    return hashlib.sha256("\n".join(lines).encode()).hexdigest()


def prepare():
    check_instance()
    counts = [int(sql(f"SELECT COUNT(*) FROM {table} WHERE id BETWEEN 984000 AND 984999"))
              for table in TABLES]
    if any(counts):
        expect(counts == [25, 73, 1, 3, 1, 3] and all(int(sql(
            f"SELECT COUNT(*) FROM {table} WHERE id BETWEEN 984000 AND 984999 AND creator='ops4' AND tenant_id=1"
        )) == n for table, n in zip(TABLES, counts)), "Occupied IDs or partial fixture. No rows changed.")
        print("Existing OPS4 data retained.")
        return
    expect(sql("SELECT COUNT(*) FROM mes_pro_work_order WHERE tenant_id=1 AND status=1 AND deleted=0") == "0",
           "Use a clean local lab without other open orders")
    expect(sql("SELECT COUNT(*) FROM mes_md_item WHERE id IN (900101,900102,900103) AND tenant_id=1 AND deleted=0")
           == "3", "Lab seed missing")
    statements = ["""START TRANSACTION;
INSERT INTO mes_md_item(id,code,name,unit_measure_id,item_type_id,creator,tenant_id)
SELECT 984001,'OPS4-MAT','运维压测物料',unit_measure_id,item_type_id,'ops4',1 FROM mes_md_item WHERE id=900101;
INSERT INTO mes_wm_material_stock
(id,item_type_id,item_id,batch_code,warehouse_id,location_id,area_id,quantity,receipt_time,frozen,quality_hold,creator,tenant_id)
VALUES
(984001,900001,984001,'OPS4-FREE',900001,900001,900001,10.5,'2026-12-01',0,0,'ops4',1),
(984002,900001,984001,'OPS4-FROZEN',900001,900001,900001,100,'2026-12-01',1,0,'ops4',1),
(984003,900001,984001,'OPS4-HOLD',900001,900001,900001,100,'2026-12-01',0,1,'ops4',1);"""]
    for i in range(1, 26):
        order = 984000 + i
        statements.append(f"""INSERT INTO mes_pro_work_order
(id,code,name,type,product_id,quantity,request_date,status,creator,tenant_id)
VALUES ({order},'OPS4-{i:02}','运维压测工单 {i:02}',1,900103,1,'{DATE}',1,'ops4',1);""")
        if i == 25:  # NO_BOM is not a shortage
            continue
        statements.append(f"""INSERT INTO mes_pro_work_order_bom(id,work_order_id,item_id,quantity,creator,tenant_id)
VALUES ({984100+i},{order},900101,1,'ops4',1), ({984200+i},{order},900102,2,'ops4',1),
({984300+i},{order},984001,{8.5 if i % 2 else 6.5},'ops4',1);""")
    statements.append("""INSERT INTO mes_pro_work_order_bom(id,work_order_id,item_id,quantity,creator,tenant_id)
VALUES (984400,984004,984001,0.000001,'ops4',1);
INSERT INTO mes_pro_material_reservation
(id,work_order_id,item_id,material_stock_id,quantity,allocated_quantity,creator,tenant_id)
VALUES (984001,984001,984001,984001,4,4,'ops4',1);
INSERT INTO mes_wm_transaction
(id,work_order_id,biz_type,biz_id,biz_code,item_id,warehouse_id,quantity,transaction_time,creator,tenant_id)
VALUES (984001,984003,115,984001,'OPS4-ISSUE',984001,900002,3,'2026-12-14','ops4',1),
(984002,984003,116,984002,'OPS4-RETURN',984001,900002,-1,'2026-12-15','ops4',1),
(984003,984005,116,984003,'OPS4-NEG',984001,900002,-1,'2026-12-15','ops4',1);
COMMIT;
SELECT 'ops4_ready';""")
    expect(sql("\n".join(statements), "ops4 fixture") == "ops4_ready", "Fixture was not acknowledged")
    print("Added 25 OPS4 work orders, 73 BOM rows and isolated material cases.")


def verify_business(token, request):
    rows = request(BOARD, token)
    expect({int(row["workOrderId"]) for row in rows} == EXPECTED, "Unexpected shortage IDs")
    responses = {}
    for path in (DASH, DASH + "&workshopId=900001", DASH + "&workstationId=900001",
                 "/mes/pro/work-order/page?pageNo=1&pageSize=10", "/mes/pro/work-order/get?id=984004"):
        data = request(path, token)
        if path.startswith(DASH):
            expect(data.pop("updatedAt", None) and data["shortageWorkOrderCount"] == len(EXPECTED),
                   "Dashboard count mismatch")
        responses[path] = hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest()
    return responses


if __name__ == "__main__":
    from verify import login, request, USERS
    prepare()
    with login(USERS[0]) as token:
        print("Business controls:", len(verify_business(token, request)), "data:", dataset()[:12])
