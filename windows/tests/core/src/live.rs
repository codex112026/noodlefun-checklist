//! Explicit local-only integration test. Start a fresh isolated server without approval.
#[test]
#[ignore = "requires an empty loopback Go test server"]
fn rust_sender_and_receiver_on_go_server() {
    use crate::{receiver, sender};
    use serde_json::{json, Value};
    let base = std::env::var("HD_TEST_ORIGIN").unwrap();
    let port = base
        .strip_prefix("http://127.0.0.1:")
        .unwrap()
        .parse::<u16>()
        .unwrap();
    assert_eq!(base, format!("http://127.0.0.1:{port}"));
    let agent = ureq::AgentBuilder::new().redirects(0).build();
    let register = |name: &str| -> (String, String) {
        let res: Value = agent
            .post(&format!("{base}/api/v1/devices/register"))
            .send_json(json!({"name":name,"platform":"windows"}))
            .unwrap()
            .into_json()
            .unwrap();
        (
            res["token"].as_str().unwrap().into(),
            res["deviceId"].as_str().unwrap().into(),
        )
    };
    let (a, id) = register("Sender");
    let (b, target) = register("Receiver");
    let temp = std::env::temp_dir().join(format!("hd-r5-native-{}", std::process::id()));
    let dir = temp.join("inbox");
    std::fs::create_dir(&temp).unwrap();
    std::fs::create_dir(&dir).unwrap();
    let path = temp.join("sample.txt");
    std::fs::write(&path, "HomeDrop-test").unwrap();
    let tx = sender::Sender::new();
    tx.load_history(temp.join("send-history.json")).unwrap();
    let rx = receiver::Receiver::new();
    rx.load_history(temp.join("receive-history.json")).unwrap();
    rx.configure(&base, dir.to_str().unwrap(), "");
    let send = |targets: Vec<String>, method: &str| {
        let (me, peers) = sender::registry(&base, &a, &id, &targets, method).unwrap();
        let k = tx
            .enqueue(
                &base,
                &a,
                &[path.display().to_string()],
                &me,
                &peers,
                "26.12.29",
            )
            .unwrap()[0];
        let n=std::cell::Cell::new(0);
        let switched=std::cell::Cell::new(false);
        tx.start_routed(k,&base,&|force|{
            let i=n.get();n.set(i+1);
            if force{switched.set(true);}
            if i==1 && !force {"http://127.0.0.1:9".into()} else {base.clone()}
        },&a,&|| {},&|| true);
        assert!(switched.get(),"upload didn't exercise route recovery");
        let rec = tx
            .snapshot_for(&base, &a)
            .items
            .into_iter()
            .find(|r| r.id == k)
            .unwrap();
        assert_eq!(rec.status, "waiting", "{:?}", rec.error);
        rec
    };
    let web = send(vec![], "auto");
    assert_eq!(web.target, "web");
    assert_eq!(web.pickup_code.unwrap().len(), 4);
    let link = format!("{base}/api/v1/devices/{target}/link");
    let auth = format!("Bearer {a}");
    agent
        .post(&link)
        .set("Authorization", &auth)
        .call()
        .unwrap();
    let rec = send(vec![target.clone()], "auto");
    assert_eq!(rec.target, "device");
    agent
        .delete(&link)
        .set("Authorization", &auth)
        .call()
        .unwrap();
    assert!(sender::registry(&base, &a, &id, &[target], "selected").is_err());
    assert!(rx.poll_once(&b, &|| {}, &|_, _| {}, 0, &|| true));
    assert_eq!(
        std::fs::read_to_string(dir.join("sample.txt")).unwrap(),
        "HomeDrop-test"
    );
    assert!(rx.poll_once(&b, &|| {}, &|_, _| {}, 0, &|| true));
    assert_eq!(dir.read_dir().unwrap().count(), 1);
    tx.refresh_status(&base, &base, &a);
    assert_eq!(
        tx.snapshot_for(&base, &a)
            .items
            .into_iter()
            .find(|r| r.id == rec.id)
            .unwrap()
            .status,
        "delivered"
    );
    std::fs::remove_dir_all(temp).unwrap();
}
