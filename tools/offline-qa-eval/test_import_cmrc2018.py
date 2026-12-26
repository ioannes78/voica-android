import unittest
from import_cmrc2018 import convert

def fixture():
    return {"data":[{"title":"文章"+str(i),"paragraphs":[{"context":"甲😀乙证据"+str(i),
        "qas":[{"id":str(i),"question":"证据是什么","answers":[{"text":"乙证据","answer_start":2}]}]}]}
        for i in range(40)]}

class ImportTest(unittest.TestCase):
    def test_reproducible_and_unicode(self):
        raw=fixture()
        a,b=convert(raw,"fixed",5)
        self.assertEqual((a,b),convert(raw,"fixed",5))
        self.assertEqual([],b)
        for row in a["development"]+a["holdout"]:
            ans=row["answers"][0]
            self.assertEqual("乙证据",row["context"][ans["start"]:ans["endExclusive"]])
        self.assertFalse({r["groupId"] for r in a["development"]}&{r["groupId"] for r in a["holdout"]})
    def test_duplicate_id_fails(self):
        raw=fixture()
        raw["data"][1]["paragraphs"][0]["qas"][0]["id"]="0"
        with self.assertRaises(ValueError):
            convert(raw,"fixed",5)
    def test_bad_span_rejected(self):
        raw=fixture()
        raw["data"][0]["paragraphs"][0]["qas"][0]["answers"][0]["answer_start"]=1
        _,rejected=convert(raw,"fixed",5)
        self.assertEqual(["invalid_answer_span","no_valid_answer"],[r["reason"] for r in rejected])
    def test_duplicate_context_grouped(self):
        raw=fixture()
        raw["data"][1]["paragraphs"][0]["context"]=raw["data"][0]["paragraphs"][0]["context"]
        a,_=convert(raw,"fixed",10)
        self.assertFalse({r["contextHash"] for r in a["development"]}&{r["contextHash"] for r in a["holdout"]})
    def test_insufficient_pool_fails(self):
        with self.assertRaises(ValueError):
            convert(fixture(),"fixed",100)
if __name__=="__main__":
    unittest.main()
